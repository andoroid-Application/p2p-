package com.example.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.p2p.EntryStatus
import com.example.p2p.InstalledAppItem
import com.example.p2p.InstalledAppsAndFolderHelper
import com.example.p2p.ItemKind
import com.example.p2p.LinkExpiryOption
import com.example.p2p.LinkServerState
import com.example.p2p.LinkShareHttpServer
import com.example.p2p.LinkSourceType
import com.example.p2p.LogCategory
import com.example.p2p.LogDirection
import com.example.p2p.MediaStoreHelper
import com.example.p2p.P2pProtocol
import com.example.p2p.P2pRepository
import com.example.p2p.P2pServiceState
import com.example.p2p.P2pTransferService
import com.example.p2p.SharedEntry
import com.example.p2p.SharedLinkRecord
import com.example.p2p.SplitApkMerger
import com.example.p2p.TargetScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.nio.charset.StandardCharsets

enum class MainTab(val labelJa: String) {
    SHARE("共有"),
    LINKS("リンク"),
    QUEUE("キュー"),
    LOG("ログ")
}

class P2pViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext

    val serviceState: StateFlow<P2pServiceState> = P2pRepository.state
    val linkState: StateFlow<LinkServerState> = P2pRepository.linkState

    private val _selectedTab = MutableStateFlow(MainTab.SHARE)
    val selectedTab: StateFlow<MainTab> = _selectedTab.asStateFlow()

    private val _selectedTarget = MutableStateFlow(TargetScope.ALL.wireName)
    val selectedTarget: StateFlow<String> = _selectedTarget.asStateFlow()

    private val _composerText = MutableStateFlow("")
    val composerText: StateFlow<String> = _composerText.asStateFlow()

    private val _selectedLogFilter = MutableStateFlow<LogCategory?>(null)
    val selectedLogFilter: StateFlow<LogCategory?> = _selectedLogFilter.asStateFlow()

    private val _isSettingsOpen = MutableStateFlow(false)
    val isSettingsOpen: StateFlow<Boolean> = _isSettingsOpen.asStateFlow()

    private val _isAppPickerOpen = MutableStateFlow(false)
    val isAppPickerOpen: StateFlow<Boolean> = _isAppPickerOpen.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppItem>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppItem>> = _installedApps.asStateFlow()

    private val _isLoadingApps = MutableStateFlow(false)
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps.asStateFlow()

    private val _includeSystemApps = MutableStateFlow(false)
    val includeSystemApps: StateFlow<Boolean> = _includeSystemApps.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    init {
        P2pRepository.ensureInitialized(appContext)
        P2pRepository.refreshLocalAddresses()
    }

    fun startServiceIfNeeded() {
        if (!serviceState.value.isRunning) {
            P2pTransferService.start(appContext)
        }
    }

    fun autoCheckHostSilent() {
        if (serviceState.value.isRunning) {
            P2pTransferService.checkSilent(appContext)
        }
    }

    fun toggleService() {
        if (serviceState.value.isRunning) {
            P2pTransferService.stop(appContext)
            _snackbarEvents.tryEmit("常駐サービスを停止しました")
        } else {
            P2pTransferService.start(appContext)
            _snackbarEvents.tryEmit("常駐サービスを開始しました")
        }
    }

    fun reconnectService() {
        P2pTransferService.reconnect(appContext)
        _snackbarEvents.tryEmit("役割を再判定しています")
    }

    fun checkNow() {
        P2pTransferService.checkNow(appContext)
    }

    fun pingHost() {
        P2pTransferService.ping(appContext)
    }

    fun selectTab(tab: MainTab) {
        _selectedTab.value = tab
        if (tab == MainTab.LINKS) {
            P2pRepository.refreshLocalAddresses()
        }
    }

    fun selectTarget(targetWire: String) {
        _selectedTarget.value = targetWire
    }

    fun updateComposerText(text: String) {
        _composerText.value = text
    }

    fun selectLogFilter(category: LogCategory?) {
        _selectedLogFilter.value = category
    }

    fun openSettings() {
        _isSettingsOpen.value = true
    }

    fun closeSettings() {
        _isSettingsOpen.value = false
    }

    fun sendComposerText() {
        val text = _composerText.value.trim()
        if (text.isEmpty()) return
        val target = _selectedTarget.value
        if (!serviceState.value.isRunning) {
            P2pTransferService.start(appContext)
        }
        P2pTransferService.sendText(appContext, text, target)
        _composerText.value = ""
    }

    fun sendPickedFile(uri: Uri) {
        val target = _selectedTarget.value
        if (!serviceState.value.isRunning) {
            P2pTransferService.start(appContext)
        }
        P2pTransferService.sendFile(appContext, uri, target)
        _snackbarEvents.tryEmit("ファイルを送信キューへ渡しました")
    }

    fun copyTextToClipboard(text: String, label: String = "テキストをコピーしました") {
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("shared_text", text))
        _snackbarEvents.tryEmit(label)
    }

    fun shareText(text: String) {
        MediaStoreHelper.shareText(appContext, text)
    }

    fun saveTextEntryToDownloads(entry: SharedEntry) {
        val body = entry.textContent ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val result = MediaStoreHelper.saveToDownloads(
                context = appContext,
                fileName = entry.fileName,
                mimeType = "text/plain",
                data = body.toByteArray(StandardCharsets.UTF_8)
            )
            result.onSuccess { saved ->
                P2pRepository.updateEntryStatus(
                    id = entry.id,
                    status = EntryStatus.SAVED,
                    savedUriString = saved.uriString,
                    savedDisplayLocation = saved.displayLocation
                )
                P2pRepository.appendLog(
                    LogCategory.STORAGE,
                    LogDirection.SYS,
                    "テキスト保存完了: ${saved.displayLocation}"
                )
                _snackbarEvents.tryEmit("保存しました: ${saved.displayLocation}")
            }.onFailure { err ->
                P2pRepository.appendLog(
                    LogCategory.ERROR,
                    LogDirection.SYS,
                    "テキスト保存失敗: ${err.message}"
                )
                _snackbarEvents.tryEmit("保存に失敗しました: ${err.message}")
            }
        }
    }

    fun openSavedFile(entry: SharedEntry) {
        val uri = entry.savedUriString ?: return
        val opened = MediaStoreHelper.openSavedUri(appContext, uri, entry.mimeType)
        if (!opened) {
            _snackbarEvents.tryEmit("このファイルを開けるアプリが見つかりません")
        }
    }

    fun saveSettings(
        displayName: String,
        hostAddress: String,
        portText: String,
        allowLanBind: Boolean,
        autoSaveText: Boolean,
        shouldReconnect: Boolean
    ) {
        val port = portText.toIntOrNull() ?: P2pProtocol.DEFAULT_PORT
        P2pRepository.updateConfig(appContext) {
            it.copy(
                displayName = displayName,
                hostAddress = hostAddress,
                port = port,
                allowLanBind = allowLanBind,
                autoSaveTextToDownloads = autoSaveText
            )
        }
        _isSettingsOpen.value = false
        if (shouldReconnect) {
            P2pTransferService.reconnect(appContext)
            _snackbarEvents.tryEmit("設定を保存し再接続しました")
        } else {
            _snackbarEvents.tryEmit("設定を保存しました")
        }
    }

    fun clearQueue() {
        P2pRepository.hostQueue.clear()
        P2pRepository.refreshQueueSnapshot()
        P2pRepository.appendLog(LogCategory.SERVICE, LogDirection.SYS, "hostQueueをクリアしました")
        _snackbarEvents.tryEmit("キューをクリアしました")
    }

    fun clearLogs() {
        P2pRepository.clearLogs()
        _snackbarEvents.tryEmit("ログを消去しました")
    }

    fun clearHistory() {
        P2pRepository.clearEntries()
        _snackbarEvents.tryEmit("共有履歴を消去しました")
    }

    // --- URL Link Sharing Actions ---

    fun toggleLinkServer() {
        if (linkState.value.isRunning) {
            P2pTransferService.stopLinkServer(appContext)
            _snackbarEvents.tryEmit("URL共有サーバーを停止しました")
        } else {
            P2pRepository.refreshLocalAddresses()
            P2pTransferService.startLinkServer(appContext)
            _snackbarEvents.tryEmit("URL共有サーバーを起動しました")
        }
    }

    fun refreshLinkAddresses() {
        P2pRepository.refreshLocalAddresses()
        _snackbarEvents.tryEmit("接続URLを更新しました")
    }

    fun selectLinkHost(host: String) {
        P2pRepository.selectLinkHost(host)
    }

    fun selectLinkExpiry(option: LinkExpiryOption) {
        P2pRepository.selectLinkExpiry(option)
    }

    fun openAppPicker() {
        _isAppPickerOpen.value = true
        loadInstalledApps(_includeSystemApps.value)
    }

    fun closeAppPicker() {
        _isAppPickerOpen.value = false
    }

    fun toggleIncludeSystemApps(include: Boolean) {
        _includeSystemApps.value = include
        loadInstalledApps(include)
    }

    private fun loadInstalledApps(includeSystem: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoadingApps.value = true
            val list = InstalledAppsAndFolderHelper.queryInstalledApps(appContext, includeSystem)
            _installedApps.value = list
            _isLoadingApps.value = false
        }
    }

    private fun ensureLinkServerStarted() {
        if (!linkState.value.isRunning) {
            P2pRepository.refreshLocalAddresses()
            P2pTransferService.startLinkServer(appContext)
        }
    }

    private fun computeExpiryMs(): Long? {
        val dur = linkState.value.selectedExpiry.durationMs ?: return null
        return System.currentTimeMillis() + dur
    }

    fun createLinksFromFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        ensureLinkServerStarted()
        viewModelScope.launch(Dispatchers.IO) {
            var created = 0
            for (uri in uris) {
                runCatching {
                    appContext.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                val meta = queryUriMeta(uri)
                val token = LinkShareHttpServer.generateToken()
                val now = System.currentTimeMillis()
                val record = SharedLinkRecord(
                    token = token,
                    title = meta.displayName,
                    fileName = P2pProtocol.sanitizeFileName(meta.displayName),
                    mimeType = meta.mimeType,
                    sizeBytes = meta.sizeBytes,
                    sourceType = LinkSourceType.FILE,
                    createdAtMs = now,
                    expiresAtMs = computeExpiryMs(),
                    contentUriString = uri.toString()
                )
                P2pRepository.registerLink(record)
                P2pRepository.appendLog(
                    LogCategory.SERVICE,
                    LogDirection.SYS,
                    "URL発行(ファイル): ${record.fileName} (/s/$token)"
                )
                created++
            }
            _selectedTab.value = MainTab.LINKS
            _snackbarEvents.tryEmit("${created}件のURLリンクを発行しました")
        }
    }

    fun createLinkFromFolder(treeUri: Uri) {
        ensureLinkServerStarted()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val folderName = InstalledAppsAndFolderHelper.getTreeDisplayName(appContext, treeUri)
            val children = InstalledAppsAndFolderHelper.listFolderChildren(appContext, treeUri)
            if (children.isEmpty()) {
                _snackbarEvents.tryEmit("フォルダ内に共有できるファイルが見つかりませんでした")
                return@launch
            }
            val totalSize = children.sumOf { it.sizeBytes }
            val token = LinkShareHttpServer.generateToken()
            val record = SharedLinkRecord(
                token = token,
                title = folderName,
                fileName = P2pProtocol.sanitizeFileName(folderName),
                mimeType = "inode/directory",
                sizeBytes = totalSize,
                sourceType = LinkSourceType.FOLDER,
                createdAtMs = System.currentTimeMillis(),
                expiresAtMs = computeExpiryMs(),
                contentUriString = treeUri.toString(),
                bundleChildren = children
            )
            P2pRepository.registerLink(record)
            P2pRepository.appendLog(
                LogCategory.SERVICE,
                LogDirection.SYS,
                "URL発行(フォルダ ${children.size}件): $folderName (/s/$token)"
            )
            _selectedTab.value = MainTab.LINKS
            _snackbarEvents.tryEmit("フォルダ「$folderName」（${children.size}件）をURL化しました")
        }
    }

    fun createLinkFromApp(app: InstalledAppItem) {
        ensureLinkServerStarted()
        _isAppPickerOpen.value = false
        viewModelScope.launch(Dispatchers.IO) {
            val token = LinkShareHttpServer.generateToken()
            val isSplitApp = app.isSplitApk && app.apkParts.size > 1
            var mergedFilePath: String? = null
            var isMergedSingleApk = false
            var effectiveSize = app.totalApkSizeBytes

            if (isSplitApp) {
                _snackbarEvents.tryEmit("「${app.label}」の分割APK（全${app.apkParts.size}個）を1つのAPKに統合中…")
                val mergeRes = SplitApkMerger.mergeAndSign(
                    context = appContext,
                    token = token,
                    parts = app.apkParts,
                    minSdkVersion = app.minSdkVersion,
                    onProgress = { msg ->
                        P2pRepository.appendLog(LogCategory.SERVICE, LogDirection.SYS, msg)
                    }
                )
                mergeRes.onSuccess { mergedApk ->
                    mergedFilePath = mergedApk.absolutePath
                    effectiveSize = mergedApk.length()
                    isMergedSingleApk = true
                }.onFailure { err ->
                    P2pRepository.appendLog(
                        LogCategory.ERROR,
                        LogDirection.SYS,
                        "単体APK統合に失敗したため.apksで共有します(${app.label}): ${err.message}"
                    )
                    val bundleRes = InstalledAppsAndFolderHelper.createApksBundleFile(
                        context = appContext,
                        token = token,
                        parts = app.apkParts
                    )
                    bundleRes.onSuccess { file ->
                        mergedFilePath = file.absolutePath
                        effectiveSize = file.length()
                        isMergedSingleApk = false
                    }.onFailure { bundleErr ->
                        P2pRepository.appendLog(
                            LogCategory.ERROR,
                            LogDirection.SYS,
                            ".apksバンドル作成失敗(${app.label}): ${bundleErr.message}"
                        )
                        _snackbarEvents.tryEmit("APKの統合に失敗しました: ${err.message}")
                        return@launch
                    }
                }
            } else {
                val apkFile = File(app.apkPath)
                effectiveSize = if (apkFile.exists()) apkFile.length() else app.apkSizeBytes
            }

            val useApkExt = !isSplitApp || isMergedSingleApk
            val ext = if (useApkExt) ".apk" else ".apks"
            val mime = if (useApkExt) "application/vnd.android.package-archive" else "application/octet-stream"
            val safeName = P2pProtocol.sanitizeFileName("${app.label}_${app.versionName}$ext")
            val record = SharedLinkRecord(
                token = token,
                title = app.label,
                fileName = safeName,
                mimeType = mime,
                sizeBytes = effectiveSize,
                sourceType = LinkSourceType.APP_APK,
                createdAtMs = System.currentTimeMillis(),
                expiresAtMs = computeExpiryMs(),
                localFilePath = if (isSplitApp) null else app.apkPath,
                bundleCacheFilePath = mergedFilePath,
                packageName = app.packageName,
                appVersion = app.versionName,
                isSplitApk = isSplitApp,
                isMergedSingleApk = isMergedSingleApk,
                minSdkVersion = app.minSdkVersion,
                targetSdkVersion = app.targetSdkVersion,
                supportedAbis = app.supportedAbis,
                apkParts = app.apkParts,
                playStoreUrl = app.playStoreUrl
            )
            P2pRepository.registerLink(record)
            P2pRepository.appendLog(
                LogCategory.SERVICE,
                LogDirection.SYS,
                when {
                    isMergedSingleApk -> "URL発行(単体APK統合済・署名済 全${app.apkParts.size}個): ${app.label} (/s/$token)"
                    isSplitApp -> "URL発行(分割APK .apks 全${app.apkParts.size}個): ${app.label} (/s/$token)"
                    else -> "URL発行(単体APK): ${app.label} (/s/$token)"
                }
            )
            _selectedTab.value = MainTab.LINKS
            _snackbarEvents.tryEmit(
                when {
                    isMergedSingleApk -> "「${app.label}」を1つのAPKに統合してURL化しました"
                    isSplitApp -> "統合失敗のため.apks形式で共有URLを作成しました"
                    else -> "「${app.label}」の共有URLを作成しました"
                }
            )
        }
    }

    fun createLinkFromSharedEntry(entry: SharedEntry) {
        ensureLinkServerStarted()
        val token = LinkShareHttpServer.generateToken()
        val isText = entry.kind == ItemKind.TEXT && !entry.textContent.isNullOrEmpty()
        val record = SharedLinkRecord(
            token = token,
            title = if (isText) entry.textContent!!.take(32) else entry.fileName,
            fileName = entry.fileName,
            mimeType = entry.mimeType,
            sizeBytes = entry.sizeBytes,
            sourceType = if (isText) LinkSourceType.TEXT else LinkSourceType.FILE,
            createdAtMs = System.currentTimeMillis(),
            expiresAtMs = computeExpiryMs(),
            contentUriString = entry.savedUriString,
            textContent = if (isText) entry.textContent else null
        )
        P2pRepository.registerLink(record)
        val url = linkState.value.pageUrl(token)
        copyTextToClipboard(url, "共有URLを作成してコピーしました")
        _selectedTab.value = MainTab.LINKS
    }

    fun sendUrlToP2pFeed(url: String, title: String) {
        if (!serviceState.value.isRunning) {
            P2pTransferService.start(appContext)
        }
        val body = "$title\n$url"
        P2pTransferService.sendText(appContext, body, _selectedTarget.value)
        _selectedTab.value = MainTab.SHARE
        _snackbarEvents.tryEmit("共有URLをP2Pフィードへ送信しました")
    }

    fun openUrlInBrowser(url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        } catch (_: Exception) {
            _snackbarEvents.tryEmit("ブラウザを開けませんでした")
        }
    }

    fun revokeLink(token: String) {
        P2pRepository.revokeLink(token)
        P2pRepository.appendLog(LogCategory.SERVICE, LogDirection.SYS, "共有URL停止: /s/$token")
        _snackbarEvents.tryEmit("共有URLを停止しました")
    }

    fun clearAllLinks() {
        P2pRepository.clearLinks()
        P2pRepository.appendLog(LogCategory.SERVICE, LogDirection.SYS, "全共有URLを停止・消去しました")
        _snackbarEvents.tryEmit("すべてのURLリンクを停止しました")
    }

    private data class UriMeta(
        val displayName: String,
        val sizeBytes: Long,
        val mimeType: String
    )

    private fun queryUriMeta(uri: Uri): UriMeta {
        var displayName = "shared_file"
        var size = 0L
        runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        val mime = appContext.contentResolver.getType(uri) ?: "application/octet-stream"
        return UriMeta(displayName, size, mime)
    }
}
