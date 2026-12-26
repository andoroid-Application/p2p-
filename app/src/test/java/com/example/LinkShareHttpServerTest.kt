package com.example

import com.example.p2p.ApkPartEntry
import com.example.p2p.InstalledAppsAndFolderHelper
import com.example.p2p.LinkPayloadResolver
import com.example.p2p.LinkShareHttpServer
import com.example.p2p.LinkSourceType
import com.example.p2p.LogCategory
import com.example.p2p.ResolvedStream
import com.example.p2p.SharedLinkRecord
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LinkShareHttpServerTest {

    @Test
    fun tokenValidationRejectsTraversalAndShortTokens() {
        val valid = LinkShareHttpServer.generateToken()
        assertTrue(LinkShareHttpServer.isValidToken(valid))
        assertFalse(LinkShareHttpServer.isValidToken("../etc/passwd"))
        assertFalse(LinkShareHttpServer.isValidToken("short"))
        assertFalse(LinkShareHttpServer.isValidToken("abc/defghijklmnopq"))
    }

    @Test
    fun htmlEscapingNeutralizesMarkup() {
        val escaped = LinkShareHttpServer.escapeHtml("<script>alert('x\"&')</script>")
        assertEquals("&lt;script&gt;alert(&#39;x&quot;&amp;&#39;)&lt;/script&gt;", escaped)
    }

    @Test
    fun parseByteRangeHandlesValidAndInvalidHeaders() {
        assertEquals(0L..9L, LinkShareHttpServer.parseByteRange("bytes=0-9", 100L))
        assertEquals(50L..99L, LinkShareHttpServer.parseByteRange("bytes=50-", 100L))
        assertEquals(90L..99L, LinkShareHttpServer.parseByteRange("bytes=-10", 100L))
        assertEquals(0L..99L, LinkShareHttpServer.parseByteRange("bytes=0-500", 100L))
        assertNull(LinkShareHttpServer.parseByteRange("bytes=100-120", 100L))
        assertNull(LinkShareHttpServer.parseByteRange("bytes=20-10", 100L))
        assertNull(LinkShareHttpServer.parseByteRange("items=0-5", 100L))
    }

    @Test
    fun detectSupportedAbisReadsNativeLibDirs() {
        val tempApk = File.createTempFile("abi_test_", ".apk")
        try {
            ZipOutputStream(FileOutputStream(tempApk)).use { zos ->
                zos.putNextEntry(ZipEntry("lib/arm64-v8a/libnative.so"))
                zos.write(byteArrayOf(1, 2, 3))
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("lib/armeabi-v7a/libnative.so"))
                zos.write(byteArrayOf(4, 5, 6))
                zos.closeEntry()
            }
            val abis = InstalledAppsAndFolderHelper.detectSupportedAbis(listOf(tempApk.absolutePath))
            assertEquals(listOf("arm64-v8a", "armeabi-v7a"), abis)
        } finally {
            tempApk.delete()
        }
    }

    @Test
    fun httpServerServesEscapedLandingPageDownloadsRangeAndSplitApkInfo() {
        val token = LinkShareHttpServer.generateToken()
        val splitToken = LinkShareHttpServer.generateToken()
        val payload = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".toByteArray(StandardCharsets.UTF_8)
        val records = mutableMapOf(
            token to SharedLinkRecord(
                token = token,
                title = "<Demo> 資料",
                fileName = "資料.txt",
                mimeType = "text/plain",
                sizeBytes = payload.size.toLong(),
                sourceType = LinkSourceType.FILE,
                createdAtMs = System.currentTimeMillis(),
                expiresAtMs = System.currentTimeMillis() + 60_000L
            ),
            splitToken to SharedLinkRecord(
                token = splitToken,
                title = "テスト分割アプリ",
                fileName = "テスト分割アプリ_1.0.apks",
                mimeType = "application/octet-stream",
                sizeBytes = 2048L,
                sourceType = LinkSourceType.APP_APK,
                createdAtMs = System.currentTimeMillis(),
                expiresAtMs = System.currentTimeMillis() + 60_000L,
                bundleCacheFilePath = "/tmp/fake.apks",
                packageName = "com.example.splitapp",
                appVersion = "1.0",
                isSplitApk = true,
                minSdkVersion = 24,
                targetSdkVersion = 34,
                supportedAbis = listOf("armeabi-v7a"),
                apkParts = listOf(
                    ApkPartEntry(0, "base.apk", "/tmp/base.apk", 1024L),
                    ApkPartEntry(1, "split_config.armeabi_v7a.apk", "/tmp/split.apk", 1024L)
                ),
                playStoreUrl = "https://play.google.com/store/apps/details?id=com.example.splitapp"
            )
        )
        var downloads = 0
        val resolver = object : LinkPayloadResolver {
            override fun lookup(token: String): SharedLinkRecord? = records[token]
            override fun openPayload(record: SharedLinkRecord, childIndex: Int?): ResolvedStream {
                return ResolvedStream(
                    ByteArrayInputStream(payload),
                    payload.size.toLong(),
                    record.fileName,
                    record.mimeType
                )
            }
            override fun onDownloaded(token: String, childIndex: Int?) {
                downloads++
            }
            override fun onLog(category: LogCategory, message: String) {}
        }

        val server = LinkShareHttpServer(port = 0, bindHost = "127.0.0.1", resolver = resolver)
        val port = server.start().getOrThrow()
        try {
            // Landing page HTML escaping
            val pageConn = URL("http://127.0.0.1:$port/s/$token").openConnection() as HttpURLConnection
            assertEquals(200, pageConn.responseCode)
            val html = pageConn.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue(html.contains("&lt;Demo&gt;"))
            assertTrue(html.contains("/d/$token"))
            assertEquals("nosniff", pageConn.getHeaderField("X-Content-Type-Options"))
            pageConn.disconnect()

            // Split APK landing page shows .apks bundle, individual splits, Play Store, and 32-bit warning
            val splitConn = URL("http://127.0.0.1:$port/s/$splitToken").openConnection() as HttpURLConnection
            assertEquals(200, splitConn.responseCode)
            val splitHtml = splitConn.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue(splitHtml.contains(".apks"))
            assertTrue(splitHtml.contains("/d/$splitToken/0"))
            assertTrue(splitHtml.contains("/d/$splitToken/1"))
            assertTrue(splitHtml.contains("https://play.google.com/store/apps/details?id=com.example.splitapp"))
            assertTrue(splitHtml.contains("32bit専用アプリです"))
            splitConn.disconnect()

            // Full download
            val dlConn = URL("http://127.0.0.1:$port/d/$token").openConnection() as HttpURLConnection
            assertEquals(200, dlConn.responseCode)
            assertEquals("bytes", dlConn.getHeaderField("Accept-Ranges"))
            assertArrayEquals(payload, dlConn.inputStream.readBytes())
            assertTrue(dlConn.getHeaderField("Content-Disposition").contains("attachment"))
            assertEquals(1, downloads)
            dlConn.disconnect()

            // Range download (206 Partial Content)
            val rangeConn = URL("http://127.0.0.1:$port/d/$token").openConnection() as HttpURLConnection
            rangeConn.setRequestProperty("Range", "bytes=10-15")
            assertEquals(206, rangeConn.responseCode)
            assertEquals("bytes 10-15/${payload.size}", rangeConn.getHeaderField("Content-Range"))
            assertEquals("ABCDEF", rangeConn.inputStream.bufferedReader(StandardCharsets.UTF_8).readText())
            rangeConn.disconnect()

            // Revoke and verify 404
            records.remove(token)
            val goneConn = URL("http://127.0.0.1:$port/s/$token").openConnection() as HttpURLConnection
            assertEquals(404, goneConn.responseCode)
            goneConn.disconnect()
        } finally {
            server.stop()
        }
    }

    @Test
    fun mergedSingleApkPageShowsInstallableApkButton() {
        val mergedToken = LinkShareHttpServer.generateToken()
        val records = mapOf(
            mergedToken to SharedLinkRecord(
                token = mergedToken,
                title = "統合テストアプリ",
                fileName = "統合テストアプリ_1.0.apk",
                mimeType = "application/vnd.android.package-archive",
                sizeBytes = 4096L,
                sourceType = LinkSourceType.APP_APK,
                createdAtMs = System.currentTimeMillis(),
                expiresAtMs = System.currentTimeMillis() + 60_000L,
                bundleCacheFilePath = "/tmp/merged.apk",
                packageName = "com.example.merged",
                appVersion = "1.0",
                isSplitApk = true,
                isMergedSingleApk = true,
                minSdkVersion = 24,
                targetSdkVersion = 34,
                supportedAbis = listOf("arm64-v8a"),
                apkParts = listOf(
                    ApkPartEntry(0, "base.apk", "/tmp/base.apk", 2048L),
                    ApkPartEntry(1, "split_config.arm64_v8a.apk", "/tmp/split.apk", 2048L)
                ),
                playStoreUrl = "https://play.google.com/store/apps/details?id=com.example.merged"
            )
        )
        val resolver = object : LinkPayloadResolver {
            override fun lookup(token: String): SharedLinkRecord? = records[token]
            override fun openPayload(record: SharedLinkRecord, childIndex: Int?): ResolvedStream? = null
            override fun onDownloaded(token: String, childIndex: Int?) {}
            override fun onLog(category: LogCategory, message: String) {}
        }
        val server = LinkShareHttpServer(port = 0, bindHost = "127.0.0.1", resolver = resolver)
        val port = server.start().getOrThrow()
        try {
            val conn = URL("http://127.0.0.1:$port/s/$mergedToken").openConnection() as HttpURLConnection
            assertEquals(200, conn.responseCode)
            val html = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue(html.contains("単体APK統合済"))
            assertTrue(html.contains("そのままインストール可"))
            assertTrue(html.contains("/d/$mergedToken"))
            conn.disconnect()
        } finally {
            server.stop()
        }
    }

    @Test
    fun selfSignedCertGeneratorCreatesValidRsa2048Certificate() {
        val (privateKey, cert) = com.example.p2p.SplitApkMerger.generateSelfSignedKeyAndCert()
        assertEquals("RSA", privateKey.algorithm)
        assertEquals("RSA", cert.publicKey.algorithm)
        cert.verify(cert.publicKey)
    }
}
