package com.example.p2p

enum class PeerRole(val wireName: String, val labelJa: String) {
    HOST("HOST", "ホスト"),
    GUEST("GUEST", "ゲスト"),
    UNKNOWN("UNKNOWN", "判定中")
}

enum class TargetScope(val wireName: String, val labelJa: String) {
    ALL("ALL", "全員"),
    HOST("HOST", "ホスト"),
    GUEST("GUEST", "ゲスト")
}

enum class ItemKind(val wireName: String, val labelJa: String) {
    TEXT("TEXT", "テキスト"),
    FILE("FILE", "ファイル")
}

enum class EntryStatus(val labelJa: String) {
    QUEUED("キュー待ち"),
    SENT("送信済"),
    RECEIVED("受信済"),
    SAVED("保存済"),
    FAILED("失敗")
}

enum class LogCategory(val labelJa: String) {
    NET("通信"),
    STORAGE("保存"),
    SERVICE("常駐"),
    ERROR("エラー")
}

enum class LogDirection(val symbol: String) {
    OUT("→"),
    IN("←"),
    SYS("•")
}

data class QueuedTransferItem(
    val id: String,
    val fileName: String,
    val sizeBytes: Long,
    val targetRole: String,
    val senderName: String,
    val senderId: String,
    val kind: ItemKind,
    val mimeType: String,
    val data: ByteArray,
    val createdAtMs: Long,
    val deliveredTo: Set<String> = emptySet()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QueuedTransferItem) return false
        return id == other.id &&
            fileName == other.fileName &&
            sizeBytes == other.sizeBytes &&
            targetRole == other.targetRole &&
            senderId == other.senderId &&
            createdAtMs == other.createdAtMs &&
            deliveredTo == other.deliveredTo
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + fileName.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + targetRole.hashCode()
        result = 31 * result + senderId.hashCode()
        result = 31 * result + createdAtMs.hashCode()
        result = 31 * result + deliveredTo.hashCode()
        return result
    }
}

data class QueueItemSummary(
    val id: String,
    val fileName: String,
    val sizeBytes: Long,
    val targetRole: String,
    val senderName: String,
    val kind: ItemKind,
    val createdAtMs: Long,
    val deliveredCount: Int
)

data class SharedEntry(
    val id: String,
    val kind: ItemKind,
    val fileName: String,
    val textContent: String?,
    val sizeBytes: Long,
    val mimeType: String,
    val senderName: String,
    val senderId: String,
    val targetRole: String,
    val timestampMs: Long,
    val isOutgoing: Boolean,
    val status: EntryStatus,
    val savedUriString: String? = null,
    val savedDisplayLocation: String? = null,
    val errorReason: String? = null
)

data class PeerInfo(
    val clientId: String,
    val displayName: String,
    val role: PeerRole,
    val lastSeenMs: Long,
    val address: String
)

data class ProtocolLogEntry(
    val id: Long,
    val timestampMs: Long,
    val category: LogCategory,
    val direction: LogDirection,
    val message: String
)

data class P2pConfig(
    val hostAddress: String = P2pProtocol.DEFAULT_HOST,
    val port: Int = P2pProtocol.DEFAULT_PORT,
    val pollIntervalMs: Long = P2pProtocol.POLL_INTERVAL_MS,
    val displayName: String = "ユーザー1",
    val allowLanBind: Boolean = false,
    val autoSaveTextToDownloads: Boolean = false
)

data class P2pServiceState(
    val isRunning: Boolean = false,
    val role: PeerRole = PeerRole.UNKNOWN,
    val clientId: String = "",
    val config: P2pConfig = P2pConfig(),
    val isConnected: Boolean = false,
    val secondsUntilNextPoll: Int = 5,
    val isCheckingNow: Boolean = false,
    val wakeLockActive: Boolean = false,
    val wakeLockAcquiredAtMs: Long = 0L,
    val wakeLockRenewCount: Int = 0,
    val lastPollAtMs: Long = 0L,
    val lastPingLatencyMs: Long? = null,
    val lastErrorMessage: String? = null,
    val bindAddress: String = P2pProtocol.DEFAULT_HOST,
    val queueSnapshot: List<QueueItemSummary> = emptyList(),
    val peers: List<PeerInfo> = emptyList(),
    val sharedEntries: List<SharedEntry> = emptyList(),
    val logs: List<ProtocolLogEntry> = emptyList(),
    val totalSentCount: Int = 0,
    val totalReceivedCount: Int = 0
)
