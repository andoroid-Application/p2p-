package com.example

import com.example.p2p.HostQueueManager
import com.example.p2p.ItemKind
import com.example.p2p.P2pProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class P2pProtocolTest {

    @Test
    fun readLineAndBinaryPayloadDoesNotOverread() {
        val rawPayload = byteArrayOf(0x00, 0x0A, 0x0D, 0x7F, 0x41, 0x42, 0x43)
        val out = ByteArrayOutputStream()
        P2pProtocol.writeLine(
            out,
            P2pProtocol.formatSendCommand(
                fileName = "会議 メモ (1).txt",
                sizeBytes = rawPayload.size.toLong(),
                targetRole = "GUEST",
                senderId = "host_1",
                senderName = "ホスト太郎",
                kind = ItemKind.FILE,
                mimeType = "text/plain"
            )
        )
        out.write(rawPayload)

        val input = ByteArrayInputStream(out.toByteArray())
        val line = P2pProtocol.readLine(input)
        assertNotNull(line)
        val header = P2pProtocol.parseSendHeader(line!!.split(" "))
        assertNotNull(header)
        assertEquals("会議 メモ (1).txt", header!!.fileName)
        assertEquals(rawPayload.size.toLong(), header.sizeBytes)
        assertEquals("GUEST", header.targetRole)
        assertEquals("ホスト太郎", header.senderName)
        assertEquals(ItemKind.FILE, header.kind)

        val readBytes = P2pProtocol.readExactBytes(input, header.sizeBytes.toInt())
        assertArrayEquals(rawPayload, readBytes)
    }

    @Test
    fun hostQueueDeliversOnceForSingleTargetRole() {
        val queue = HostQueueManager()
        val payload = "こんにちは".toByteArray(StandardCharsets.UTF_8)
        val queued = queue.enqueue(
            fileName = "hello.txt",
            targetRole = "HOST",
            senderName = "ゲストA",
            senderId = "guest_a",
            kind = ItemKind.TEXT,
            mimeType = "text/plain",
            data = payload
        )

        val hostList = queue.listFor("HOST", "host_1")
        assertEquals(1, hostList.size)
        assertTrue(queue.listFor("GUEST", "guest_b").isEmpty())

        val fetched = queue.fetch(queued.id, "host_1")
        assertNotNull(fetched)
        assertArrayEquals(payload, fetched!!.data)
        assertTrue(queue.listFor("HOST", "host_1").isEmpty())
        assertNull(queue.fetch(queued.id, "host_1"))
    }

    @Test
    fun hostQueueBroadcastsAllToMultipleGuestsWithoutEchoingSender() {
        val queue = HostQueueManager()
        val payload = "全員へ共有".toByteArray(StandardCharsets.UTF_8)
        val queued = queue.enqueue(
            fileName = "all.txt",
            targetRole = "ALL",
            senderName = "ユーザーA",
            senderId = "u_a",
            kind = ItemKind.TEXT,
            mimeType = "text/plain",
            data = payload
        )

        assertTrue(queue.listFor("GUEST", "u_a").isEmpty())
        assertEquals(1, queue.listFor("GUEST", "u_b").size)
        assertEquals(1, queue.listFor("HOST", "u_host").size)

        assertNotNull(queue.fetch(queued.id, "u_b"))
        assertTrue(queue.listFor("GUEST", "u_b").isEmpty())
        assertEquals(1, queue.listFor("HOST", "u_host").size)
        assertNotNull(queue.fetch(queued.id, "u_host"))
        assertTrue(queue.listFor("HOST", "u_host").isEmpty())
    }

    @Test
    fun statusLineRoundTripAndSnapshotIsNonDestructive() {
        val queue = HostQueueManager()
        val payload = "ホスト待機データ".toByteArray(StandardCharsets.UTF_8)
        val queued = queue.enqueue(
            fileName = "共有 資料 (最新).apk",
            targetRole = "HOST",
            senderName = "ゲスト 次郎",
            senderId = "guest_2",
            kind = ItemKind.FILE,
            mimeType = "application/vnd.android.package-archive",
            data = payload,
            nowMs = 1_700_000_000_000L
        )

        val snapBefore = queue.snapshot(nowMs = 1_700_000_001_000L)
        assertEquals(1, snapBefore.size)
        val line = P2pProtocol.formatStatusItemLine(snapBefore.first())
        val parsed = P2pProtocol.parseStatusItemLine(line)
        assertNotNull(parsed)
        assertEquals(queued.id, parsed!!.id)
        assertEquals("共有 資料 (最新).apk", parsed.fileName)
        assertEquals(payload.size.toLong(), parsed.sizeBytes)
        assertEquals("HOST", parsed.targetRole)
        assertEquals("ゲスト 次郎", parsed.senderName)
        assertEquals(ItemKind.FILE, parsed.kind)
        assertEquals(1_700_000_000_000L, parsed.createdAtMs)
        assertEquals(0, parsed.deliveredCount)

        // Ensure snapshot did not consume or alter queued item
        assertEquals(1, queue.snapshot(nowMs = 1_700_000_002_000L).size)
        assertEquals(1, queue.listFor("HOST", "host_1", nowMs = 1_700_000_002_000L).size)
        assertNull(P2pProtocol.parseStatusItemLine("END"))
        assertNull(P2pProtocol.parseStatusItemLine("ERR UNKNOWN_COMMAND"))
    }
}
