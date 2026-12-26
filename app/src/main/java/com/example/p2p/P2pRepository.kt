package com.example.p2p

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Shared in-process state repository bridging P2pTransferService and Compose UI.
 * User settings are stored in SharedPreferences; hostQueue and protocol logs remain in memory.
 */
object P2pRepository {
    private const val PREFS_NAME = "p2p_relay_prefs"
    private const val KEY_HOST = "host_address"
    private const val KEY_PORT = "port"
    private const val KEY_DISPLAY_NAME = "display_name"
    private const val KEY_CLIENT_ID = "client_id"
    private const val KEY_ALLOW_LAN = "allow_lan_bind"
    private const val KEY_AUTO_SAVE_TEXT = "auto_save_text"
    private const val MAX_LOGS = 200
    private const val MAX_ENTRIES = 120

    private val logSeq = AtomicLong(1L)
    private val _state = MutableStateFlow(P2pServiceState())
    val state: StateFlow<P2pServiceState> = _state.asStateFlow()

    val hostQueue = HostQueueManager()
    private val peersMap = LinkedHashMap<String, PeerInfo>()
    private val peersLock = Any()

    private val _linkState = MutableStateFlow(LinkServerState())
    val linkState: StateFlow<LinkServerState> = _linkState.asStateFlow()
    private val linksMap = LinkedHashMap<String, SharedLinkRecord>()
    private val linksLock = Any()

    @Volatile
    private var prefsInitialized = false

    fun ensureInitialized(context: Context) {
        if (prefsInitialized) return
        synchronized(this) {
            if (prefsInitialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            var savedClientId = prefs.getString(KEY_CLIENT_ID, null)
            if (savedClientId.isNullOrBlank()) {
                savedClientId = "u_" + UUID.randomUUID().toString().replace("-", "").take(6)
                prefs.edit().putString(KEY_CLIENT_ID, savedClientId).apply()
            }
            val defaultName = "ユーザー_" + savedClientId.takeLast(4).uppercase()
            val config = P2pConfig(
                hostAddress = prefs.getString(KEY_HOST, P2pProtocol.DEFAULT_HOST)
                    ?.ifBlank { P2pProtocol.DEFAULT_HOST } ?: P2pProtocol.DEFAULT_HOST,
                port = prefs.getInt(KEY_PORT, P2pProtocol.DEFAULT_PORT).coerceIn(1024, 65535),
                pollIntervalMs = P2pProtocol.POLL_INTERVAL_MS,
                displayName = prefs.getString(KEY_DISPLAY_NAME, defaultName)
                    ?.ifBlank { defaultName } ?: defaultName,
                allowLanBind = prefs.getBoolean(KEY_ALLOW_LAN, false),
                autoSaveTextToDownloads = prefs.getBoolean(KEY_AUTO_SAVE_TEXT, false)
            )
            _state.update { it.copy(clientId = savedClientId, config = config) }
            prefsInitialized = true
        }
    }

    fun updateConfig(context: Context, transform: (P2pConfig) -> P2pConfig) {
        ensureInitialized(context)
        val updated = transform(_state.value.config)
        val sanitized = updated.copy(
            hostAddress = updated.hostAddress.trim().ifBlank { P2pProtocol.DEFAULT_HOST },
            port = updated.port.coerceIn(1024, 65535),
            displayName = updated.displayName.trim().ifBlank { "ユーザー" }.take(24),
            pollIntervalMs = P2pProtocol.POLL_INTERVAL_MS
        )
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_HOST, sanitized.hostAddress)
            .putInt(KEY_PORT, sanitized.port)
            .putString(KEY_DISPLAY_NAME, sanitized.displayName)
            .putBoolean(KEY_ALLOW_LAN, sanitized.allowLanBind)
            .putBoolean(KEY_AUTO_SAVE_TEXT, sanitized.autoSaveTextToDownloads)
            .apply()
        _state.update { it.copy(config = sanitized) }
    }

    fun updateState(transform: (P2pServiceState) -> P2pServiceState) {
        _state.update(transform)
    }

    fun refreshQueueSnapshot() {
        val snap = hostQueue.snapshot()
        _state.update { it.copy(queueSnapshot = snap) }
    }

    fun replaceQueueSnapshot(snapshot: List<QueueItemSummary>) {
        _state.update { it.copy(queueSnapshot = snapshot) }
    }

    fun recordPeer(clientId: String, displayName: String, role: PeerRole, address: String) {
        if (clientId.isBlank()) return
        val now = System.currentTimeMillis()
        val list = synchronized(peersLock) {
            peersMap[clientId] = PeerInfo(
                clientId = clientId,
                displayName = displayName.ifBlank { clientId },
                role = role,
                lastSeenMs = now,
                address = address
            )
            val iter = peersMap.entries.iterator()
            while (iter.hasNext()) {
                if (now - iter.next().value.lastSeenMs > 15 * 60 * 1_000L) {
                    iter.remove()
                }
            }
            peersMap.values.sortedByDescending { it.lastSeenMs }
        }
        _state.update { it.copy(peers = list) }
    }

    fun clearPeers() {
        synchronized(peersLock) { peersMap.clear() }
        _state.update { it.copy(peers = emptyList()) }
    }

    fun appendLog(category: LogCategory, direction: LogDirection, message: String) {
        val entry = ProtocolLogEntry(
            id = logSeq.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            category = category,
            direction = direction,
            message = message
        )
        _state.update { current ->
            val updated = (listOf(entry) + current.logs).take(MAX_LOGS)
            current.copy(logs = updated)
        }
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList()) }
    }

    fun upsertEntry(entry: SharedEntry) {
        _state.update { current ->
            val idx = current.sharedEntries.indexOfFirst { it.id == entry.id }
            val next = if (idx >= 0) {
                current.sharedEntries.toMutableList().apply { set(idx, entry) }
            } else {
                (listOf(entry) + current.sharedEntries).take(MAX_ENTRIES)
            }
            current.copy(sharedEntries = next)
        }
    }

    fun updateEntryStatus(
        id: String,
        status: EntryStatus,
        savedUriString: String? = null,
        savedDisplayLocation: String? = null,
        errorReason: String? = null
    ) {
        _state.update { current ->
            val next = current.sharedEntries.map { existing ->
                if (existing.id == id) {
                    existing.copy(
                        status = status,
                        savedUriString = savedUriString ?: existing.savedUriString,
                        savedDisplayLocation = savedDisplayLocation ?: existing.savedDisplayLocation,
                        errorReason = errorReason
                    )
                } else {
                    existing
                }
            }
            current.copy(sharedEntries = next)
        }
    }

    fun clearEntries() {
        _state.update {
            it.copy(
                sharedEntries = emptyList(),
                totalSentCount = 0,
                totalReceivedCount = 0
            )
        }
    }

    // --- URL Link Sharing State ---

    fun refreshLocalAddresses() {
        val ips = InstalledAppsAndFolderHelper.getLocalIpv4Addresses()
        val primary = ips.firstOrNull() ?: P2pProtocol.DEFAULT_HOST
        _linkState.update {
            it.copy(localIpAddresses = ips, primaryHost = primary)
        }
    }

    fun selectLinkHost(host: String) {
        _linkState.update { it.copy(primaryHost = host) }
    }

    fun selectLinkExpiry(option: LinkExpiryOption) {
        _linkState.update { it.copy(selectedExpiry = option) }
    }

    fun updateLinkServerStatus(running: Boolean, port: Int, error: String? = null) {
        refreshLocalAddresses()
        _linkState.update {
            it.copy(isRunning = running, port = port, lastError = error)
        }
    }

    fun registerLink(record: SharedLinkRecord) {
        val snapshot = synchronized(linksLock) {
            linksMap[record.token] = record
            linksMap.values.sortedByDescending { it.createdAtMs }
        }
        _linkState.update { it.copy(links = snapshot) }
    }

    fun findLink(token: String): SharedLinkRecord? = synchronized(linksLock) {
        linksMap[token]
    }

    fun revokeLink(token: String) {
        val removed: SharedLinkRecord?
        val snapshot = synchronized(linksLock) {
            removed = linksMap.remove(token)
            linksMap.values.sortedByDescending { it.createdAtMs }
        }
        InstalledAppsAndFolderHelper.deleteTempBundleIfExists(removed?.bundleCacheFilePath)
        _linkState.update { it.copy(links = snapshot) }
    }

    fun clearLinks() {
        val paths: List<String?>
        synchronized(linksLock) {
            paths = linksMap.values.map { it.bundleCacheFilePath }
            linksMap.clear()
        }
        paths.forEach { InstalledAppsAndFolderHelper.deleteTempBundleIfExists(it) }
        _linkState.update { it.copy(links = emptyList()) }
    }

    fun incrementLinkDownloadCount(token: String) {
        val snapshot = synchronized(linksLock) {
            val current = linksMap[token] ?: return
            linksMap[token] = current.copy(downloadCount = current.downloadCount + 1)
            linksMap.values.sortedByDescending { it.createdAtMs }
        }
        _linkState.update { it.copy(links = snapshot) }
    }
}
