package com.example.p2p

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

class P2pTransferService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var roleJob: Job? = null
    private var wakeLockJob: Job? = null
    private var tickerJob: Job? = null
    private var serverSocket: ServerSocket? = null
    private var linkHttpServer: LinkShareHttpServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val checkNowSignal = Channel<Unit>(Channel.CONFLATED)
    private val notifiedQueueIds = LinkedHashSet<String>()

    @Volatile
    private var nextPollAtMs: Long = 0L

    @Volatile
    private var currentRole: PeerRole = PeerRole.UNKNOWN

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        P2pRepository.ensureInitialized(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        P2pRepository.ensureInitialized(this)
        val action = intent?.action ?: ACTION_START

        if (action == ACTION_STOP) {
            P2pRepository.appendLog(LogCategory.SERVICE, LogDirection.SYS, "サービス停止要求を受信")
            stopServiceInternal()
            stopSelf()
            return START_NOT_STICKY
        }

        ensureForeground()

        when (action) {
            ACTION_START -> {
                if (!P2pRepository.state.value.isRunning) {
                    startServiceLoops()
                } else {
                    // Check host immediately on app resume/restart without user action
                    checkNowSignal.trySend(Unit)
                }
            }
            ACTION_RECONNECT -> {
                P2pRepository.appendLog(LogCategory.SERVICE, LogDirection.SYS, "役割を再判定します...")
                startServiceLoops()
            }
            ACTION_CHECK_NOW -> {
                if (!P2pRepository.state.value.isRunning) {
                    startServiceLoops()
                } else {
                    triggerImmediateCheck()
                }
            }
            ACTION_CHECK_SILENT -> {
                if (!P2pRepository.state.value.isRunning) {
                    startServiceLoops()
                } else {
                    checkNowSignal.trySend(Unit)
                }
            }
            ACTION_SEND_TEXT -> {
                val text = intent?.getStringExtra(EXTRA_TEXT).orEmpty()
                val target = intent?.getStringExtra(EXTRA_TARGET_ROLE) ?: TargetScope.ALL.wireName
                if (text.isNotBlank()) {
                    serviceScope.launch { sendText(text, target) }
                }
            }
            ACTION_SEND_FILE -> {
                val uriStr = intent?.getStringExtra(EXTRA_FILE_URI)
                val target = intent?.getStringExtra(EXTRA_TARGET_ROLE) ?: TargetScope.ALL.wireName
                if (!uriStr.isNullOrBlank()) {
                    serviceScope.launch { sendFile(Uri.parse(uriStr), target) }
                }
            }
            ACTION_PING -> {
                serviceScope.launch { runPingTest() }
            }
            ACTION_START_LINK_SERVER -> {
                ensureLinkServerRunning()
            }
            ACTION_STOP_LINK_SERVER -> {
                stopLinkServer()
            }
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        P2pRepository.appendLog(
            LogCategory.SERVICE,
            LogDirection.SYS,
            "dataSync実行時間上限に達したため安全に一時停止します"
        )
        stopServiceInternal()
        stopSelf()
    }

    override fun onDestroy() {
        stopServiceInternal()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startServiceLoops() {
        roleJob?.cancel()
        closeServerSocket()

        P2pRepository.updateState {
            it.copy(
                isRunning = true,
                role = PeerRole.UNKNOWN,
                isConnected = false,
                lastErrorMessage = null
            )
        }
        updateNotification()

        if (wakeLockJob?.isActive != true) {
            wakeLockJob = serviceScope.launch { runWakeLockLoop() }
        }
        if (tickerJob?.isActive != true) {
            tickerJob = serviceScope.launch { runCountdownTicker() }
        }

        roleJob = serviceScope.launch {
            determineRoleAndRun()
        }
    }

    private fun stopServiceInternal() {
        roleJob?.cancel()
        roleJob = null
        wakeLockJob?.cancel()
        wakeLockJob = null
        tickerJob?.cancel()
        tickerJob = null
        closeServerSocket()
        stopLinkServer()
        releaseWakeLock()
        currentRole = PeerRole.UNKNOWN
        P2pRepository.updateState {
            it.copy(
                isRunning = false,
                role = PeerRole.UNKNOWN,
                isConnected = false,
                isCheckingNow = false,
                wakeLockActive = false
            )
        }
    }

    private suspend fun runWakeLockLoop() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "P2pShare::RelayWakeLock").apply {
            setReferenceCounted(false)
        }
        wakeLock = lock

        try {
            while (serviceScope.isActive) {
                try {
                    if (lock.isHeld) {
                        lock.release()
                    }
                    lock.acquire(P2pProtocol.WAKE_LOCK_TIMEOUT_MS)
                    val now = System.currentTimeMillis()
                    P2pRepository.updateState {
                        it.copy(
                            wakeLockActive = true,
                            wakeLockAcquiredAtMs = now,
                            wakeLockRenewCount = it.wakeLockRenewCount + 1
                        )
                    }
                    P2pRepository.appendLog(
                        LogCategory.SERVICE,
                        LogDirection.SYS,
                        "PARTIAL_WAKE_LOCK 取得（10分間上限・8分後に再取得）"
                    )
                } catch (e: Exception) {
                    P2pRepository.appendLog(
                        LogCategory.ERROR,
                        LogDirection.SYS,
                        "WakeLock取得失敗: ${e.message}"
                    )
                }
                delay(P2pProtocol.WAKE_LOCK_RENEW_INTERVAL_MS)
            }
        } catch (_: CancellationException) {
            // Normal stop
        } finally {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        try {
            val lock = wakeLock
            if (lock != null && lock.isHeld) {
                lock.release()
            }
        } catch (_: Exception) {
        }
        wakeLock = null
        P2pRepository.updateState { it.copy(wakeLockActive = false) }
    }

    private suspend fun runCountdownTicker() {
        while (serviceScope.isActive) {
            val target = nextPollAtMs
            val intervalSec = (P2pProtocol.POLL_INTERVAL_MS / 1000L).toInt()
            val remaining = if (target <= 0L) {
                intervalSec
            } else {
                val diff = (target - System.currentTimeMillis()).coerceAtLeast(0L)
                ceil(diff / 1000.0).toInt().coerceIn(0, intervalSec)
            }
            if (P2pRepository.state.value.secondsUntilNextPoll != remaining) {
                P2pRepository.updateState { it.copy(secondsUntilNextPoll = remaining) }
            }
            delay(250L)
        }
    }

    private suspend fun determineRoleAndRun() {
        val cfg = P2pRepository.state.value.config
        P2pRepository.appendLog(
            LogCategory.NET,
            LogDirection.OUT,
            "接続確認 ${cfg.hostAddress}:${cfg.port} (PING)"
        )
        val probeLatency = tryPing(cfg.hostAddress, cfg.port, timeoutMs = 1500)
        if (probeLatency != null) {
            // Existing host found -> become GUEST
            currentRole = PeerRole.GUEST
            P2pRepository.updateState {
                it.copy(
                    role = PeerRole.GUEST,
                    isConnected = true,
                    lastPingLatencyMs = probeLatency,
                    lastErrorMessage = null
                )
            }
            P2pRepository.recordPeer(
                clientId = P2pRepository.state.value.clientId,
                displayName = cfg.displayName,
                role = PeerRole.GUEST,
                address = cfg.hostAddress
            )
            P2pRepository.appendLog(
                LogCategory.NET,
                LogDirection.IN,
                "PONG (${probeLatency}ms) → 役割を「ゲスト」に設定"
            )
            updateNotification()
            runGuestLoop()
        } else {
            // No host listening -> become HOST
            startHostMode(cfg)
        }
    }

    private suspend fun startHostMode(cfg: P2pConfig) {
        val bindHost = if (cfg.allowLanBind) "0.0.0.0" else P2pProtocol.DEFAULT_HOST
        val server = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName(bindHost), cfg.port))
            }
        } catch (e: IOException) {
            // Port might have just been bound by another peer; retry once as guest
            P2pRepository.appendLog(
                LogCategory.ERROR,
                LogDirection.SYS,
                "ServerSocket(${cfg.port})作成失敗: ${e.message}"
            )
            P2pRepository.updateState {
                it.copy(
                    isConnected = false,
                    lastErrorMessage = "ポート${cfg.port}を開けません: ${e.message}"
                )
            }
            delay(P2pProtocol.POLL_INTERVAL_MS)
            determineRoleAndRun()
            return
        }

        serverSocket = server
        currentRole = PeerRole.HOST
        P2pRepository.updateState {
            it.copy(
                role = PeerRole.HOST,
                isConnected = true,
                bindAddress = bindHost,
                lastErrorMessage = null
            )
        }
        P2pRepository.recordPeer(
            clientId = P2pRepository.state.value.clientId,
            displayName = cfg.displayName,
            role = PeerRole.HOST,
            address = "$bindHost:${cfg.port}"
        )
        P2pRepository.appendLog(
            LogCategory.SERVICE,
            LogDirection.SYS,
            "応答なし → 自分が「ホスト」になりました ($bindHost:${cfg.port})"
        )
        updateNotification()

        val acceptJob = serviceScope.launch {
            while (isActive && !server.isClosed) {
                try {
                    val client = server.accept()
                    serviceScope.launch { handleClientSocket(client) }
                } catch (e: IOException) {
                    if (!server.isClosed) {
                        P2pRepository.appendLog(
                            LogCategory.ERROR,
                            LogDirection.SYS,
                            "acceptエラー: ${e.message}"
                        )
                    }
                    break
                }
            }
        }

        try {
            while (serviceScope.isActive && !server.isClosed) {
                deliverQueuedFor("HOST")
                nextPollAtMs = System.currentTimeMillis() + P2pProtocol.POLL_INTERVAL_MS
                withTimeoutOrNull(P2pProtocol.POLL_INTERVAL_MS) {
                    checkNowSignal.receive()
                }
            }
        } finally {
            acceptJob.cancel()
            closeServerSocket()
        }
    }

    private suspend fun runGuestLoop() {
        var consecutiveErrors = 0
        while (serviceScope.isActive && currentRole == PeerRole.GUEST) {
            val ok = pollOnce()
            if (ok) {
                consecutiveErrors = 0
                P2pRepository.updateState { it.copy(isConnected = true, lastErrorMessage = null) }
            } else {
                consecutiveErrors++
                if (consecutiveErrors >= 2) {
                    P2pRepository.appendLog(
                        LogCategory.SERVICE,
                        LogDirection.SYS,
                        "ホスト応答なし → 役割を再判定します"
                    )
                    determineRoleAndRun()
                    return
                }
            }
            nextPollAtMs = System.currentTimeMillis() + P2pProtocol.POLL_INTERVAL_MS
            withTimeoutOrNull(P2pProtocol.POLL_INTERVAL_MS) {
                checkNowSignal.receive()
            }
        }
    }

    private fun handleClientSocket(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 15_000
            val remoteAddr = sock.inetAddress?.hostAddress ?: "peer"
            try {
                val input = sock.getInputStream()
                val output = sock.getOutputStream()
                val headerLine = P2pProtocol.readLine(input) ?: return
                val tokens = headerLine.trim().split(Regex("\\s+"))
                if (tokens.isEmpty()) return

                when (tokens[0].uppercase()) {
                    "PING" -> {
                        val extras = P2pProtocol.parseKeyValues(tokens, 1)
                        val cid = extras["clientId"]
                        val name = extras["name"]?.let(P2pProtocol::decodeToken)
                        val r = if (extras["role"] == PeerRole.HOST.wireName) PeerRole.HOST else PeerRole.GUEST
                        if (!cid.isNullOrBlank()) {
                            P2pRepository.recordPeer(cid, name ?: cid, r, remoteAddr)
                        }
                        P2pProtocol.writeLine(output, "PONG")
                        P2pRepository.appendLog(LogCategory.NET, LogDirection.IN, "PING ← $remoteAddr → PONG")
                    }

                    "SEND" -> {
                        val sendHeader = P2pProtocol.parseSendHeader(tokens)
                        if (sendHeader == null) {
                            P2pProtocol.writeLine(output, "ERR INVALID_HEADER")
                            P2pRepository.appendLog(LogCategory.ERROR, LogDirection.IN, "不正なSEND: $headerLine")
                            return
                        }
                        val data = P2pProtocol.readExactBytes(input, sendHeader.sizeBytes.toInt())
                        val queued = P2pRepository.hostQueue.enqueue(
                            fileName = sendHeader.fileName,
                            targetRole = sendHeader.targetRole,
                            senderName = sendHeader.senderName,
                            senderId = sendHeader.senderId,
                            kind = sendHeader.kind,
                            mimeType = sendHeader.mimeType,
                            data = data
                        )
                        P2pRepository.recordPeer(sendHeader.senderId, sendHeader.senderName, PeerRole.GUEST, remoteAddr)
                        P2pRepository.refreshQueueSnapshot()
                        P2pProtocol.writeLine(output, "OK ${queued.id}")
                        P2pRepository.appendLog(
                            LogCategory.NET,
                            LogDirection.IN,
                            "SEND ${queued.fileName} (${MediaStoreHelper.formatBytes(queued.sizeBytes)}) → ${queued.targetRole} [id=${queued.id}]"
                        )
                        updateNotification()
                    }

                    "LIST" -> {
                        val roleArg = tokens.getOrNull(1)?.uppercase() ?: "GUEST"
                        val extras = P2pProtocol.parseKeyValues(tokens, 2)
                        val cid = extras["clientId"] ?: "guest_anon"
                        val name = extras["name"]?.let(P2pProtocol::decodeToken) ?: cid
                        P2pRepository.recordPeer(cid, name, PeerRole.GUEST, remoteAddr)
                        val items = P2pRepository.hostQueue.listFor(roleArg, cid)
                        for (item in items) {
                            P2pProtocol.writeLine(output, P2pProtocol.formatListItemLine(item))
                        }
                        P2pProtocol.writeLine(output, "END")
                        if (items.isNotEmpty()) {
                            P2pRepository.appendLog(
                                LogCategory.NET,
                                LogDirection.IN,
                                "LIST $roleArg ($name) → ${items.size}件"
                            )
                        }
                    }

                    "STATUS" -> {
                        val extras = P2pProtocol.parseKeyValues(tokens, 1)
                        val cid = extras["clientId"]
                        val name = extras["name"]?.let(P2pProtocol::decodeToken)
                        if (!cid.isNullOrBlank()) {
                            P2pRepository.recordPeer(cid, name ?: cid, PeerRole.GUEST, remoteAddr)
                        }
                        val snapshot = P2pRepository.hostQueue.snapshot()
                        for (summary in snapshot) {
                            P2pProtocol.writeLine(output, P2pProtocol.formatStatusItemLine(summary))
                        }
                        P2pProtocol.writeLine(output, "END")
                    }

                    "FETCH" -> {
                        val id = tokens.getOrNull(1)
                        if (id.isNullOrBlank()) {
                            P2pProtocol.writeLine(output, "ERR MISSING_ID")
                            return
                        }
                        val extras = P2pProtocol.parseKeyValues(tokens, 2)
                        val cid = extras["clientId"] ?: "guest_anon"
                        val item = P2pRepository.hostQueue.fetch(id, cid)
                        if (item == null) {
                            P2pProtocol.writeLine(output, "ERR NOT_FOUND")
                            P2pRepository.appendLog(LogCategory.NET, LogDirection.IN, "FETCH $id → NOT_FOUND")
                            return
                        }
                        P2pProtocol.writeLine(output, P2pProtocol.formatFetchOkHeader(item))
                        output.write(item.data)
                        output.flush()
                        P2pRepository.refreshQueueSnapshot()
                        P2pRepository.appendLog(
                            LogCategory.NET,
                            LogDirection.OUT,
                            "FETCH $id → ${item.fileName} (${MediaStoreHelper.formatBytes(item.sizeBytes)}) を配信"
                        )
                        updateNotification()
                    }

                    else -> {
                        P2pProtocol.writeLine(output, "ERR UNKNOWN_COMMAND")
                    }
                }
            } catch (e: Exception) {
                P2pRepository.appendLog(
                    LogCategory.ERROR,
                    LogDirection.SYS,
                    "クライアント処理エラー($remoteAddr): ${e.message}"
                )
            }
        }
    }

    /**
     * HOST-side 5s check: pulls HOST/ALL items from hostQueue and delivers/saves them directly.
     */
    private fun deliverQueuedFor(role: String) {
        val state = P2pRepository.state.value
        P2pRepository.updateState { it.copy(isCheckingNow = true) }
        try {
            val items = P2pRepository.hostQueue.listFor(role, state.clientId)
            if (items.isEmpty()) {
                P2pRepository.updateState {
                    it.copy(lastPollAtMs = System.currentTimeMillis(), isCheckingNow = false)
                }
                return
            }

            var delivered = 0
            var lastItemName = ""
            var incomingFromOther = 0
            for (summary in items) {
                val item = P2pRepository.hostQueue.fetch(summary.id, state.clientId) ?: continue
                handleDeliveredItem(
                    id = item.id,
                    fileName = item.fileName,
                    sizeBytes = item.sizeBytes,
                    targetRole = item.targetRole,
                    kind = item.kind,
                    mimeType = item.mimeType,
                    senderId = item.senderId,
                    senderName = item.senderName,
                    createdAtMs = item.createdAtMs,
                    data = item.data
                )
                if (item.senderId != state.clientId) {
                    incomingFromOther++
                    lastItemName = item.fileName
                }
                delivered++
            }
            P2pRepository.refreshQueueSnapshot()
            P2pRepository.updateState {
                it.copy(
                    lastPollAtMs = System.currentTimeMillis(),
                    isCheckingNow = false,
                    totalReceivedCount = it.totalReceivedCount + delivered
                )
            }
            P2pRepository.appendLog(
                LogCategory.NET,
                LogDirection.IN,
                "deliverQueuedFor(\"$role\") → ${delivered}件を処理"
            )
            updateNotification()
            if (incomingFromOther > 0) {
                postIncomingNotification(
                    title = "ホストで${incomingFromOther}件を受信",
                    body = if (incomingFromOther == 1) lastItemName else "最新: $lastItemName ほか"
                )
            }
        } catch (e: Exception) {
            P2pRepository.updateState { it.copy(isCheckingNow = false, lastErrorMessage = e.message) }
            P2pRepository.appendLog(LogCategory.ERROR, LogDirection.SYS, "ホスト受信エラー: ${e.message}")
        }
    }

    /**
     * GUEST-side 5s check: sends LIST GUEST, then FETCH <id> for each new item.
     */
    private fun pollOnce(): Boolean {
        val state = P2pRepository.state.value
        val cfg = state.config
        P2pRepository.updateState { it.copy(isCheckingNow = true) }
        return try {
            val pendingList = mutableListOf<P2pProtocol.ListItemLine>()
            Socket().use { sock ->
                sock.connect(InetSocketAddress(cfg.hostAddress, cfg.port), 2500)
                sock.soTimeout = 5000
                val cmd = "LIST ${PeerRole.GUEST.wireName} clientId=${P2pProtocol.encodeToken(state.clientId)} name=${P2pProtocol.encodeToken(cfg.displayName)}"
                P2pProtocol.writeLine(sock.getOutputStream(), cmd)
                val input = sock.getInputStream()
                while (true) {
                    val line = P2pProtocol.readLine(input) ?: break
                    if (line == "END") break
                    P2pProtocol.parseListItemLine(line)?.let(pendingList::add)
                }
            }

            var fetchedCount = 0
            var lastFetchedName = ""
            for (meta in pendingList) {
                Socket().use { sock ->
                    sock.connect(InetSocketAddress(cfg.hostAddress, cfg.port), 2500)
                    sock.soTimeout = 15000
                    val fetchCmd = "FETCH ${meta.id} clientId=${P2pProtocol.encodeToken(state.clientId)}"
                    P2pProtocol.writeLine(sock.getOutputStream(), fetchCmd)
                    val input = sock.getInputStream()
                    val headerLine = P2pProtocol.readLine(input) ?: return@use
                    val fetchHeader = P2pProtocol.parseFetchOkHeader(headerLine) ?: return@use
                    val data = P2pProtocol.readExactBytes(input, fetchHeader.sizeBytes.toInt())
                    handleDeliveredItem(
                        id = fetchHeader.id,
                        fileName = fetchHeader.fileName,
                        sizeBytes = fetchHeader.sizeBytes,
                        targetRole = meta.targetRole,
                        kind = fetchHeader.kind,
                        mimeType = fetchHeader.mimeType,
                        senderId = fetchHeader.senderId,
                        senderName = fetchHeader.senderName,
                        createdAtMs = fetchHeader.createdAtMs,
                        data = data
                    )
                    lastFetchedName = fetchHeader.fileName
                    fetchedCount++
                }
            }

            val prevQueueSize = P2pRepository.state.value.queueSnapshot.size
            val hostStatusSnapshot = fetchHostQueueStatus(state, cfg)
            var queueChanged = false
            var newQueuedItem: QueueItemSummary? = null
            if (hostStatusSnapshot != null) {
                queueChanged = hostStatusSnapshot.size != prevQueueSize
                P2pRepository.replaceQueueSnapshot(hostStatusSnapshot)
                synchronized(notifiedQueueIds) {
                    val activeIds = hostStatusSnapshot.map { it.id }.toSet()
                    notifiedQueueIds.retainAll(activeIds)
                    for (summary in hostStatusSnapshot) {
                        if (summary.id !in notifiedQueueIds) {
                            notifiedQueueIds.add(summary.id)
                            if (newQueuedItem == null) {
                                newQueuedItem = summary
                            }
                        }
                    }
                }
            }

            if (fetchedCount > 0) {
                P2pRepository.appendLog(
                    LogCategory.NET,
                    LogDirection.IN,
                    "pollOnce() → ${fetchedCount}件を受信"
                )
            }
            P2pRepository.updateState {
                it.copy(
                    lastPollAtMs = System.currentTimeMillis(),
                    isCheckingNow = false,
                    isConnected = true,
                    totalReceivedCount = it.totalReceivedCount + fetchedCount
                )
            }
            if (fetchedCount > 0 || queueChanged) updateNotification()
            val detectedNewItem = newQueuedItem
            if (fetchedCount > 0) {
                postIncomingNotification(
                    title = "ホストから${fetchedCount}件を自動受信",
                    body = if (fetchedCount == 1) lastFetchedName else "最新: $lastFetchedName ほか"
                )
            } else if (detectedNewItem != null && hostStatusSnapshot != null) {
                postIncomingNotification(
                    title = "ホスト上に待機アイテム（計${hostStatusSnapshot.size}件）",
                    body = "${detectedNewItem.senderName} → ${detectedNewItem.targetRole}: ${detectedNewItem.fileName}"
                )
            }
            true
        } catch (e: Exception) {
            P2pRepository.updateState {
                it.copy(
                    isCheckingNow = false,
                    isConnected = false,
                    lastErrorMessage = "ホスト接続エラー: ${e.message}"
                )
            }
            P2pRepository.appendLog(LogCategory.ERROR, LogDirection.OUT, "pollOnce失敗: ${e.message}")
            false
        }
    }

    /**
     * Read-only host queue peek (STATUS). Safe on older hosts that don't support STATUS.
     */
    private fun fetchHostQueueStatus(state: P2pServiceState, cfg: P2pConfig): List<QueueItemSummary>? {
        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(cfg.hostAddress, cfg.port), 2000)
                sock.soTimeout = 3000
                val cmd = "STATUS clientId=${P2pProtocol.encodeToken(state.clientId)} name=${P2pProtocol.encodeToken(cfg.displayName)}"
                P2pProtocol.writeLine(sock.getOutputStream(), cmd)
                val input = sock.getInputStream()
                val items = mutableListOf<QueueItemSummary>()
                while (true) {
                    val line = P2pProtocol.readLine(input) ?: break
                    if (line == "END") break
                    if (line.startsWith("ERR ")) return null
                    P2pProtocol.parseStatusItemLine(line)?.let(items::add)
                }
                items.sortedByDescending { it.createdAtMs }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun handleDeliveredItem(
        id: String,
        fileName: String,
        sizeBytes: Long,
        targetRole: String,
        kind: ItemKind,
        mimeType: String,
        senderId: String,
        senderName: String,
        createdAtMs: Long,
        data: ByteArray
    ) {
        val state = P2pRepository.state.value
        val textBody = if (kind == ItemKind.TEXT) {
            data.toString(StandardCharsets.UTF_8)
        } else {
            null
        }
        val shouldSave = kind == ItemKind.FILE || state.config.autoSaveTextToDownloads

        var savedUri: String? = null
        var savedLoc: String? = null
        var status = EntryStatus.RECEIVED
        var errorMsg: String? = null

        if (shouldSave) {
            val saveRes = MediaStoreHelper.saveToDownloads(this, fileName, mimeType, data)
            saveRes.onSuccess { res ->
                savedUri = res.uriString
                savedLoc = res.displayLocation
                status = EntryStatus.SAVED
                P2pRepository.appendLog(
                    LogCategory.STORAGE,
                    LogDirection.SYS,
                    "MediaStore保存完了: ${res.displayLocation} (${MediaStoreHelper.formatBytes(sizeBytes)})"
                )
            }.onFailure { err ->
                errorMsg = err.message
                P2pRepository.appendLog(
                    LogCategory.ERROR,
                    LogDirection.SYS,
                    "MediaStore保存失敗($fileName): ${err.message}"
                )
            }
        }

        val isSelf = senderId == state.clientId
        val existingEntry = state.sharedEntries.firstOrNull { it.id == id }
        val entry = SharedEntry(
            id = id,
            kind = kind,
            fileName = fileName,
            textContent = textBody,
            sizeBytes = sizeBytes,
            mimeType = mimeType,
            senderName = senderName,
            senderId = senderId,
            targetRole = targetRole,
            timestampMs = createdAtMs,
            isOutgoing = existingEntry?.isOutgoing ?: isSelf,
            status = status,
            savedUriString = savedUri,
            savedDisplayLocation = savedLoc,
            errorReason = errorMsg
        )
        P2pRepository.upsertEntry(entry)
    }

    private fun sendText(text: String, targetRole: String) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "msg_$stamp.txt"
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        sendPayload(
            fileName = fileName,
            bytes = bytes,
            targetRole = targetRole,
            kind = ItemKind.TEXT,
            mimeType = "text/plain",
            textContent = text
        )
    }

    private fun sendFile(uri: Uri, targetRole: String) {
        val picked = MediaStoreHelper.readPickedFile(this, uri)
        picked.onSuccess { fileData ->
            sendPayload(
                fileName = fileData.fileName,
                bytes = fileData.bytes,
                targetRole = targetRole,
                kind = ItemKind.FILE,
                mimeType = fileData.mimeType,
                textContent = null
            )
        }.onFailure { err ->
            P2pRepository.appendLog(LogCategory.ERROR, LogDirection.SYS, "ファイル読込失敗: ${err.message}")
            P2pRepository.updateState { it.copy(lastErrorMessage = err.message) }
        }
    }

    private fun sendPayload(
        fileName: String,
        bytes: ByteArray,
        targetRole: String,
        kind: ItemKind,
        mimeType: String,
        textContent: String?
    ) {
        val state = P2pRepository.state.value
        val cfg = state.config
        val upperTarget = targetRole.uppercase()

        if (currentRole == PeerRole.HOST) {
            val queued = P2pRepository.hostQueue.enqueue(
                fileName = fileName,
                targetRole = upperTarget,
                senderName = cfg.displayName,
                senderId = state.clientId,
                kind = kind,
                mimeType = mimeType,
                data = bytes
            )
            P2pRepository.refreshQueueSnapshot()
            P2pRepository.upsertEntry(
                SharedEntry(
                    id = queued.id,
                    kind = kind,
                    fileName = queued.fileName,
                    textContent = textContent,
                    sizeBytes = queued.sizeBytes,
                    mimeType = mimeType,
                    senderName = cfg.displayName,
                    senderId = state.clientId,
                    targetRole = upperTarget,
                    timestampMs = queued.createdAtMs,
                    isOutgoing = true,
                    status = EntryStatus.QUEUED
                )
            )
            P2pRepository.updateState { it.copy(totalSentCount = it.totalSentCount + 1) }
            P2pRepository.appendLog(
                LogCategory.NET,
                LogDirection.OUT,
                "hostQueue登録: ${queued.fileName} (${MediaStoreHelper.formatBytes(queued.sizeBytes)}) → $upperTarget [id=${queued.id}]"
            )
            updateNotification()
            if (upperTarget == PeerRole.HOST.wireName) {
                checkNowSignal.trySend(Unit)
            }
        } else {
            val sendCmd = P2pProtocol.formatSendCommand(
                fileName = fileName,
                sizeBytes = bytes.size.toLong(),
                targetRole = upperTarget,
                senderId = state.clientId,
                senderName = cfg.displayName,
                kind = kind,
                mimeType = mimeType
            )
            try {
                Socket().use { sock ->
                    sock.connect(InetSocketAddress(cfg.hostAddress, cfg.port), 3000)
                    sock.soTimeout = 15000
                    val output = sock.getOutputStream()
                    P2pProtocol.writeLine(output, sendCmd)
                    output.write(bytes)
                    output.flush()
                    val response = P2pProtocol.readLine(sock.getInputStream()) ?: "ERR NO_RESPONSE"
                    if (response.startsWith("OK ")) {
                        val id = response.removePrefix("OK ").trim()
                        P2pRepository.upsertEntry(
                            SharedEntry(
                                id = id,
                                kind = kind,
                                fileName = P2pProtocol.sanitizeFileName(fileName),
                                textContent = textContent,
                                sizeBytes = bytes.size.toLong(),
                                mimeType = mimeType,
                                senderName = cfg.displayName,
                                senderId = state.clientId,
                                targetRole = upperTarget,
                                timestampMs = System.currentTimeMillis(),
                                isOutgoing = true,
                                status = EntryStatus.SENT
                            )
                        )
                        P2pRepository.updateState {
                            it.copy(
                                totalSentCount = it.totalSentCount + 1,
                                isConnected = true,
                                lastErrorMessage = null
                            )
                        }
                        P2pRepository.appendLog(
                            LogCategory.NET,
                            LogDirection.OUT,
                            "SEND $fileName (${MediaStoreHelper.formatBytes(bytes.size.toLong())}) → $upperTarget [$response]"
                        )
                    } else {
                        P2pRepository.appendLog(LogCategory.ERROR, LogDirection.IN, "SEND失敗: $response")
                        P2pRepository.updateState { it.copy(lastErrorMessage = "送信失敗: $response") }
                    }
                }
            } catch (e: Exception) {
                P2pRepository.appendLog(LogCategory.ERROR, LogDirection.OUT, "SEND送信エラー: ${e.message}")
                P2pRepository.updateState { it.copy(lastErrorMessage = "送信エラー: ${e.message}") }
            }
        }
    }

    private fun runPingTest() {
        val state = P2pRepository.state.value
        val cfg = state.config
        P2pRepository.appendLog(
            LogCategory.NET,
            LogDirection.OUT,
            "PING → ${cfg.hostAddress}:${cfg.port}"
        )
        val latency = tryPing(cfg.hostAddress, cfg.port, timeoutMs = 2000)
        if (latency != null) {
            P2pRepository.updateState {
                it.copy(lastPingLatencyMs = latency, lastErrorMessage = null)
            }
            P2pRepository.appendLog(
                LogCategory.NET,
                LogDirection.IN,
                "PONG ← ${cfg.hostAddress}:${cfg.port} (${latency}ms)"
            )
        } else {
            P2pRepository.updateState {
                it.copy(lastPingLatencyMs = null, lastErrorMessage = "PING応答なし")
            }
            P2pRepository.appendLog(
                LogCategory.ERROR,
                LogDirection.IN,
                "PINGタイムアウト (${cfg.hostAddress}:${cfg.port})"
            )
        }
    }

    private fun tryPing(host: String, port: Int, timeoutMs: Int): Long? {
        val start = System.currentTimeMillis()
        val state = P2pRepository.state.value
        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, port), timeoutMs)
                sock.soTimeout = timeoutMs
                val pingLine = if (state.clientId.isNotBlank()) {
                    "PING clientId=${P2pProtocol.encodeToken(state.clientId)} role=${currentRole.wireName} name=${P2pProtocol.encodeToken(state.config.displayName)}"
                } else {
                    "PING"
                }
                P2pProtocol.writeLine(sock.getOutputStream(), pingLine)
                val resp = P2pProtocol.readLine(sock.getInputStream())
                if (resp?.trim() == "PONG") {
                    (System.currentTimeMillis() - start).coerceAtLeast(1L)
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun triggerImmediateCheck() {
        P2pRepository.appendLog(LogCategory.NET, LogDirection.SYS, "「今すぐ確認」を実行")
        checkNowSignal.trySend(Unit)
    }

    private fun closeServerSocket() {
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    private fun ensureLinkServerRunning() {
        serviceScope.launch {
            val existing = linkHttpServer
            if (existing != null && existing.isRunning) {
                P2pRepository.updateLinkServerStatus(true, existing.actualPort, null)
                return@launch
            }
            val server = LinkShareHttpServer(
                port = LinkShareHttpServer.DEFAULT_HTTP_PORT,
                bindHost = "0.0.0.0",
                resolver = AndroidLinkPayloadResolver(applicationContext)
            )
            server.start().onSuccess { port ->
                linkHttpServer = server
                P2pRepository.updateLinkServerStatus(true, port, null)
                updateNotification()
            }.onFailure { err ->
                P2pRepository.updateLinkServerStatus(false, LinkShareHttpServer.DEFAULT_HTTP_PORT, err.message)
                P2pRepository.appendLog(LogCategory.ERROR, LogDirection.SYS, "HTTP共有サーバー起動失敗: ${err.message}")
            }
        }
    }

    private fun stopLinkServer() {
        linkHttpServer?.stop()
        linkHttpServer = null
        P2pRepository.updateLinkServerStatus(false, LinkShareHttpServer.DEFAULT_HTTP_PORT, null)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.service_channel_description)
                setShowBadge(false)
            }
            val alertChannel = NotificationChannel(
                ALERT_CHANNEL_ID,
                getString(R.string.alert_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.alert_channel_description)
                setShowBadge(true)
            }
            nm.createNotificationChannel(serviceChannel)
            nm.createNotificationChannel(alertChannel)
        }
    }

    private fun postIncomingNotification(title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            3,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openPending)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(ALERT_NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Ignored when notification permission is revoked at runtime
        }
    }

    private fun ensureForeground() {
        val notification = buildNotification()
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

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val st = P2pRepository.state.value
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val checkIntent = Intent(this, P2pTransferService::class.java).apply {
            action = ACTION_CHECK_NOW
        }
        val checkPending = PendingIntent.getService(
            this,
            1,
            checkIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, P2pTransferService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = "P2P共有 · ${st.role.labelJa} (${st.config.hostAddress}:${st.config.port})"
        val content = "5秒ごとに確認中 · キュー ${st.queueSnapshot.size}件 · 受信 ${st.totalReceivedCount}件"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(content)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notif_action_check_now), checkPending)
            .addAction(0, getString(R.string.notif_action_stop), stopPending)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "p2p_relay_service_channel"
        const val ALERT_CHANNEL_ID = "p2p_relay_alert_channel"
        const val NOTIFICATION_ID = 8765
        const val ALERT_NOTIFICATION_ID = 8766

        const val ACTION_START = "com.example.p2p.START"
        const val ACTION_STOP = "com.example.p2p.STOP"
        const val ACTION_CHECK_NOW = "com.example.p2p.CHECK_NOW"
        const val ACTION_CHECK_SILENT = "com.example.p2p.CHECK_SILENT"
        const val ACTION_RECONNECT = "com.example.p2p.RECONNECT"
        const val ACTION_SEND_TEXT = "com.example.p2p.SEND_TEXT"
        const val ACTION_SEND_FILE = "com.example.p2p.SEND_FILE"
        const val ACTION_PING = "com.example.p2p.PING"
        const val ACTION_START_LINK_SERVER = "com.example.p2p.START_LINK_SERVER"
        const val ACTION_STOP_LINK_SERVER = "com.example.p2p.STOP_LINK_SERVER"

        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_FILE_URI = "extra_file_uri"
        const val EXTRA_TARGET_ROLE = "extra_target_role"

        private fun startCompat(context: Context, intent: Intent) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun start(context: Context) {
            startCompat(context, Intent(context, P2pTransferService::class.java).apply {
                action = ACTION_START
            })
        }

        fun stop(context: Context) {
            context.startService(Intent(context, P2pTransferService::class.java).apply {
                action = ACTION_STOP
            })
        }

        fun checkNow(context: Context) {
            startCompat(context, Intent(context, P2pTransferService::class.java).apply {
                action = ACTION_CHECK_NOW
            })
        }

        fun checkSilent(context: Context) {
            startCompat(context, Intent(context, P2pTransferService::class.java).apply {
                action = ACTION_CHECK_SILENT
            })
        }

        fun reconnect(context: Context) {
            startCompat(context, Intent(context, P2pTransferService::class.java).apply {
                action = ACTION_RECONNECT
            })
        }

        fun sendText(context: Context, text: String, targetRole: String) {
            startCompat(context, Intent(context, P2pTransferService::class.java).apply {
                action = ACTION_SEND_TEXT
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_TARGET_ROLE, targetRole)
            })
        }

        fun sendFile(context: Context, uri: Uri, targetRole: String) {
            startCompat(context, Intent(context, P2pTransferService::class.java).apply {
                action = ACTION_SEND_FILE
                putExtra(EXTRA_FILE_URI, uri.toString())
                putExtra(EXTRA_TARGET_ROLE, targetRole)
            })
        }

        fun ping(context: Context) {
            startCompat(context, Intent(context, P2pTransferService::class.java).apply {
                action = ACTION_PING
            })
        }

        fun startLinkServer(context: Context) {
            startCompat(context, Intent(context, P2pTransferService::class.java).apply {
                action = ACTION_START_LINK_SERVER
            })
        }

        fun stopLinkServer(context: Context) {
            startCompat(context, Intent(context, P2pTransferService::class.java).apply {
                action = ACTION_STOP_LINK_SERVER
            })
        }
    }
}
