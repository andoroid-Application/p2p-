package com.example.p2p

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Simple newline-delimited P2P protocol specification:
 * - PING [clientId=<id>] [role=<role>] [name=<encoded>] -> PONG
 * - SEND <encodedFileName> <size> <targetRole> [senderId=<id>] [sender=<encoded>] [kind=<TEXT|FILE>] [mime=<encoded>] + <raw bytes> -> OK <id> | ERR <reason>
 * - LIST <role> [clientId=<id>] [name=<encoded>] -> <id> <encodedFileName> <size> <targetRole> <kind> <senderId> <encodedSender> <createdAtMs> <encodedMime> ... END
 * - STATUS [clientId=<id>] [name=<encoded>] -> <id> <encodedFileName> <size> <targetRole> <kind> <encodedSender> <createdAtMs> <deliveredCount> ... END (read-only peek)
 * - FETCH <id> [clientId=<id>] -> OK <id> <encodedFileName> <size> <kind> <senderId> <encodedSender> <createdAtMs> <encodedMime> + <raw bytes> | ERR <reason>
 */
object P2pProtocol {
    const val DEFAULT_HOST = "127.0.0.1"
    const val DEFAULT_PORT = 8765
    const val POLL_INTERVAL_MS = 5_000L
    const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1_000L
    const val WAKE_LOCK_RENEW_INTERVAL_MS = 8 * 60 * 1_000L
    const val MAX_FILE_SIZE_BYTES = 20L * 1024L * 1024L
    const val MAX_QUEUE_ITEMS = 120
    const val QUEUE_ITEM_TTL_MS = 30 * 60 * 1_000L

    fun encodeToken(raw: String): String {
        return URLEncoder.encode(raw, StandardCharsets.UTF_8.name())
    }

    fun decodeToken(encoded: String): String {
        return try {
            URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
        } catch (_: IllegalArgumentException) {
            encoded
        }
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").trim()
        return cleaned.ifEmpty { "shared_file.bin" }.take(120)
    }

    fun writeLine(output: OutputStream, line: String) {
        val bytes = (line + "\n").toByteArray(StandardCharsets.UTF_8)
        output.write(bytes)
        output.flush()
    }

    /**
     * Reads a single UTF-8 line byte-by-byte without over-reading into subsequent raw binary payloads.
     */
    fun readLine(input: InputStream, maxLength: Int = 8192): String? {
        val buffer = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buffer.size() == 0) null else buffer.toString(StandardCharsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                break
            }
            if (b != '\r'.code) {
                if (buffer.size() >= maxLength) {
                    throw IllegalStateException("Protocol line exceeded max length")
                }
                buffer.write(b)
            }
        }
        return buffer.toString(StandardCharsets.UTF_8.name())
    }

    fun readExactBytes(input: InputStream, size: Int): ByteArray {
        val data = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(data, offset, size - offset)
            if (read == -1) {
                throw EOFException("Expected $size bytes, got $offset")
            }
            offset += read
        }
        return data
    }

    fun parseKeyValues(tokens: List<String>, startIndex: Int): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (i in startIndex until tokens.size) {
            val token = tokens[i]
            val eqIdx = token.indexOf('=')
            if (eqIdx > 0 && eqIdx < token.length - 1) {
                map[token.substring(0, eqIdx)] = token.substring(eqIdx + 1)
            }
        }
        return map
    }

    data class SendHeader(
        val fileName: String,
        val sizeBytes: Long,
        val targetRole: String,
        val senderId: String,
        val senderName: String,
        val kind: ItemKind,
        val mimeType: String
    )

    fun parseSendHeader(tokens: List<String>): SendHeader? {
        if (tokens.size < 4 || tokens[0] != "SEND") return null
        val fileName = sanitizeFileName(decodeToken(tokens[1]))
        val size = tokens[2].toLongOrNull() ?: return null
        if (size < 0L || size > MAX_FILE_SIZE_BYTES) return null
        val targetRole = tokens[3].uppercase()
        val extras = parseKeyValues(tokens, 4)
        val senderId = extras["senderId"] ?: "unknown"
        val senderName = extras["sender"]?.let(::decodeToken) ?: senderId
        val kind = when (extras["kind"]?.uppercase()) {
            ItemKind.TEXT.wireName -> ItemKind.TEXT
            else -> ItemKind.FILE
        }
        val mime = extras["mime"]?.let(::decodeToken)
            ?: if (kind == ItemKind.TEXT) "text/plain" else "application/octet-stream"
        return SendHeader(
            fileName = fileName,
            sizeBytes = size,
            targetRole = targetRole,
            senderId = senderId,
            senderName = senderName,
            kind = kind,
            mimeType = mime
        )
    }

    fun formatSendCommand(
        fileName: String,
        sizeBytes: Long,
        targetRole: String,
        senderId: String,
        senderName: String,
        kind: ItemKind,
        mimeType: String
    ): String {
        return buildString {
            append("SEND ")
            append(encodeToken(sanitizeFileName(fileName)))
            append(' ')
            append(sizeBytes)
            append(' ')
            append(targetRole.uppercase())
            append(" senderId=").append(encodeToken(senderId))
            append(" sender=").append(encodeToken(senderName))
            append(" kind=").append(kind.wireName)
            append(" mime=").append(encodeToken(mimeType))
        }
    }

    data class ListItemLine(
        val id: String,
        val fileName: String,
        val sizeBytes: Long,
        val targetRole: String,
        val kind: ItemKind,
        val senderId: String,
        val senderName: String,
        val createdAtMs: Long,
        val mimeType: String
    )

    fun formatListItemLine(item: QueuedTransferItem): String {
        return listOf(
            item.id,
            encodeToken(item.fileName),
            item.sizeBytes.toString(),
            item.targetRole,
            item.kind.wireName,
            encodeToken(item.senderId),
            encodeToken(item.senderName),
            item.createdAtMs.toString(),
            encodeToken(item.mimeType)
        ).joinToString(" ")
    }

    fun parseListItemLine(line: String): ListItemLine? {
        val t = line.split(" ")
        if (t.size < 3) return null
        val id = t[0]
        val fileName = decodeToken(t[1])
        val size = t[2].toLongOrNull() ?: return null
        val targetRole = t.getOrNull(3) ?: "GUEST"
        val kind = if (t.getOrNull(4) == ItemKind.TEXT.wireName) ItemKind.TEXT else ItemKind.FILE
        val senderId = t.getOrNull(5)?.let(::decodeToken) ?: "peer"
        val senderName = t.getOrNull(6)?.let(::decodeToken) ?: senderId
        val createdAt = t.getOrNull(7)?.toLongOrNull() ?: System.currentTimeMillis()
        val mime = t.getOrNull(8)?.let(::decodeToken) ?: "application/octet-stream"
        return ListItemLine(id, fileName, size, targetRole, kind, senderId, senderName, createdAt, mime)
    }

    fun formatFetchOkHeader(item: QueuedTransferItem): String {
        return listOf(
            "OK",
            item.id,
            encodeToken(item.fileName),
            item.data.size.toString(),
            item.kind.wireName,
            encodeToken(item.senderId),
            encodeToken(item.senderName),
            item.createdAtMs.toString(),
            encodeToken(item.mimeType)
        ).joinToString(" ")
    }

    fun parseFetchOkHeader(line: String): ListItemLine? {
        val t = line.split(" ")
        if (t.size < 4 || t[0] != "OK") return null
        val id = t[1]
        val fileName = decodeToken(t[2])
        val size = t[3].toLongOrNull() ?: return null
        val kind = if (t.getOrNull(4) == ItemKind.TEXT.wireName) ItemKind.TEXT else ItemKind.FILE
        val senderId = t.getOrNull(5)?.let(::decodeToken) ?: "peer"
        val senderName = t.getOrNull(6)?.let(::decodeToken) ?: senderId
        val createdAt = t.getOrNull(7)?.toLongOrNull() ?: System.currentTimeMillis()
        val mime = t.getOrNull(8)?.let(::decodeToken) ?: "application/octet-stream"
        return ListItemLine(id, fileName, size, "GUEST", kind, senderId, senderName, createdAt, mime)
    }

    fun formatStatusItemLine(summary: QueueItemSummary): String {
        return listOf(
            summary.id,
            encodeToken(summary.fileName),
            summary.sizeBytes.toString(),
            summary.targetRole,
            summary.kind.wireName,
            encodeToken(summary.senderName),
            summary.createdAtMs.toString(),
            summary.deliveredCount.toString()
        ).joinToString(" ")
    }

    fun parseStatusItemLine(line: String): QueueItemSummary? {
        val t = line.split(" ")
        if (t.size < 8) return null
        val id = t[0]
        if (id == "ERR" || id == "END") return null
        val fileName = decodeToken(t[1])
        val size = t[2].toLongOrNull() ?: return null
        val targetRole = t[3]
        val kind = if (t[4] == ItemKind.TEXT.wireName) ItemKind.TEXT else ItemKind.FILE
        val senderName = decodeToken(t[5])
        val createdAt = t[6].toLongOrNull() ?: return null
        val deliveredCount = t[7].toIntOrNull() ?: 0
        return QueueItemSummary(
            id = id,
            fileName = fileName,
            sizeBytes = size,
            targetRole = targetRole,
            senderName = senderName,
            kind = kind,
            createdAtMs = createdAt,
            deliveredCount = deliveredCount
        )
    }
}

/**
 * Thread-safe in-memory host queue storing undelivered files & text messages by targetRole.
 */
class HostQueueManager(
    private val maxItems: Int = P2pProtocol.MAX_QUEUE_ITEMS,
    private val ttlMs: Long = P2pProtocol.QUEUE_ITEM_TTL_MS
) {
    private val lock = Any()
    private val items = LinkedHashMap<String, QueuedTransferItem>()

    fun enqueue(
        fileName: String,
        targetRole: String,
        senderName: String,
        senderId: String,
        kind: ItemKind,
        mimeType: String,
        data: ByteArray,
        nowMs: Long = System.currentTimeMillis()
    ): QueuedTransferItem = synchronized(lock) {
        pruneLocked(nowMs)
        val id = UUID.randomUUID().toString().replace("-", "").take(10)
        val item = QueuedTransferItem(
            id = id,
            fileName = P2pProtocol.sanitizeFileName(fileName),
            sizeBytes = data.size.toLong(),
            targetRole = targetRole.uppercase(),
            senderName = senderName,
            senderId = senderId,
            kind = kind,
            mimeType = mimeType,
            data = data,
            createdAtMs = nowMs
        )
        items[id] = item
        while (items.size > maxItems) {
            val oldestKey = items.keys.firstOrNull() ?: break
            items.remove(oldestKey)
        }
        item
    }

    fun listFor(
        role: String,
        clientId: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<QueuedTransferItem> = synchronized(lock) {
        pruneLocked(nowMs)
        val upperRole = role.uppercase()
        items.values.filter { item ->
            if (clientId in item.deliveredTo) return@filter false
            when (item.targetRole) {
                "ALL" -> item.senderId != clientId
                upperRole -> true
                clientId.uppercase() -> true
                else -> false
            }
        }
    }

    fun fetch(
        id: String,
        clientId: String,
        nowMs: Long = System.currentTimeMillis()
    ): QueuedTransferItem? = synchronized(lock) {
        pruneLocked(nowMs)
        val item = items[id] ?: return null
        if (clientId in item.deliveredTo) return null
        val updated = item.copy(deliveredTo = item.deliveredTo + clientId)
        if (item.targetRole == "ALL") {
            items[id] = updated
        } else {
            items.remove(id)
        }
        updated
    }

    fun snapshot(nowMs: Long = System.currentTimeMillis()): List<QueueItemSummary> = synchronized(lock) {
        pruneLocked(nowMs)
        items.values.map {
            QueueItemSummary(
                id = it.id,
                fileName = it.fileName,
                sizeBytes = it.sizeBytes,
                targetRole = it.targetRole,
                senderName = it.senderName,
                kind = it.kind,
                createdAtMs = it.createdAtMs,
                deliveredCount = it.deliveredTo.size
            )
        }.sortedByDescending { it.createdAtMs }
    }

    fun clear() = synchronized(lock) {
        items.clear()
    }

    private fun pruneLocked(nowMs: Long) {
        val iterator = items.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMs - entry.value.createdAtMs > ttlMs) {
                iterator.remove()
            }
        }
    }
}
