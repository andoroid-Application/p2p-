package com.example.p2p

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ResolvedStream(
    val inputStream: InputStream,
    val contentLength: Long,
    val fileName: String,
    val mimeType: String,
    val asciiFallbackName: String? = null
)

interface LinkPayloadResolver {
    fun lookup(token: String): SharedLinkRecord?
    fun openPayload(record: SharedLinkRecord, childIndex: Int?): ResolvedStream?
    fun onDownloaded(token: String, childIndex: Int?)
    fun onLog(category: LogCategory, message: String)
}

/**
 * Lightweight embedded HTTP/1.1 server enabling anyone with a web browser (no app install required)
 * to download explicitly shared files, folder bundles, text notes, single APKs, or split APK (.apks) bundles.
 * Supports HTTP byte-range requests (206 Partial Content) for reliable large APK downloads.
 */
class LinkShareHttpServer(
    private val port: Int = DEFAULT_HTTP_PORT,
    private val bindHost: String = "0.0.0.0",
    private val resolver: LinkPayloadResolver
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    val isRunning: Boolean
        get() = serverSocket?.let { !it.isClosed } == true

    val actualPort: Int
        get() = serverSocket?.localPort ?: port

    fun start(): Result<Int> = runCatching {
        if (isRunning) return@runCatching actualPort
        val server = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName(bindHost), port))
        }
        serverSocket = server
        acceptJob = scope.launch {
            while (isActive && !server.isClosed) {
                try {
                    val client = server.accept()
                    launch { handleClient(client) }
                } catch (e: IOException) {
                    if (!server.isClosed) {
                        resolver.onLog(LogCategory.ERROR, "HTTP共有サーバー acceptエラー: ${e.message}")
                    }
                    break
                }
            }
        }
        resolver.onLog(LogCategory.SERVICE, "HTTP共有サーバー起動 ($bindHost:${server.localPort})")
        server.localPort
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        resolver.onLog(LogCategory.SERVICE, "HTTP共有サーバー停止")
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 30_000
            try {
                val input = sock.getInputStream()
                val output = sock.getOutputStream()

                val requestLine = P2pProtocol.readLine(input, maxLength = 4096) ?: return
                var rangeHeader: String? = null
                var headerCount = 0
                while (headerCount < 64) {
                    val header = P2pProtocol.readLine(input, maxLength = 4096) ?: break
                    if (header.isEmpty()) break
                    if (header.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = header.substringAfter(':').trim()
                    }
                    headerCount++
                }

                val parts = requestLine.split(" ")
                if (parts.size < 2) {
                    sendSimpleError(output, 400, "Bad Request", "不正なリクエストです。", headOnly = false)
                    return
                }
                val method = parts[0].uppercase(Locale.US)
                val headOnly = method == "HEAD"
                if (method != "GET" && method != "HEAD") {
                    sendSimpleError(output, 405, "Method Not Allowed", "GETのみ対応しています。", headOnly)
                    return
                }

                val rawPath = parts[1].substringBefore('?')
                val segments = rawPath.trimStart('/').split('/')

                when {
                    segments.size == 2 && segments[0] == "s" && isValidToken(segments[1]) -> {
                        serveLandingPage(output, segments[1], headOnly)
                    }
                    segments.size == 2 && segments[0] == "d" && isValidToken(segments[1]) -> {
                        serveDownload(output, segments[1], null, rangeHeader, headOnly)
                    }
                    segments.size == 3 && segments[0] == "d" && isValidToken(segments[1]) -> {
                        val childIdx = segments[2].toIntOrNull()
                        if (childIdx == null || childIdx < 0) {
                            sendSimpleError(output, 400, "Bad Request", "ファイル指定が不正です。", headOnly)
                        } else {
                            serveDownload(output, segments[1], childIdx, rangeHeader, headOnly)
                        }
                    }
                    rawPath == "/" -> {
                        sendHtml(output, 200, "OK", renderIndexHtml(), headOnly)
                    }
                    else -> {
                        sendSimpleError(output, 404, "Not Found", "共有リンクが見つかりません。", headOnly)
                    }
                }
            } catch (_: Exception) {
                // Client disconnected or timed out cleanly
            }
        }
    }

    private fun serveLandingPage(output: OutputStream, token: String, headOnly: Boolean) {
        val record = resolver.lookup(token)
        if (record == null) {
            sendSimpleError(output, 404, "Not Found", "この共有リンクは停止または削除されました。", headOnly)
            return
        }
        if (record.isExpired()) {
            sendSimpleError(output, 410, "Gone", "この共有リンクの有効期限が切れています。", headOnly)
            return
        }
        sendHtml(output, 200, "OK", renderSharePageHtml(record), headOnly)
    }

    private fun serveDownload(
        output: OutputStream,
        token: String,
        childIndex: Int?,
        rangeHeader: String?,
        headOnly: Boolean
    ) {
        val record = resolver.lookup(token)
        if (record == null) {
            sendSimpleError(output, 404, "Not Found", "この共有リンクは停止または削除されました。", headOnly)
            return
        }
        if (record.isExpired()) {
            sendSimpleError(output, 410, "Gone", "この共有リンクの有効期限が切れています。", headOnly)
            return
        }

        val resolved = resolver.openPayload(record, childIndex)
        if (resolved == null) {
            sendSimpleError(output, 404, "Not Found", "対象ファイルを読み込めませんでした。", headOnly)
            return
        }

        resolved.inputStream.use { stream ->
            val totalLength = resolved.contentLength
            val byteRange = if (totalLength > 0L) parseByteRange(rangeHeader, totalLength) else null
            if (rangeHeader != null && totalLength > 0L && byteRange == null) {
                val headers = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                    "Content-Range: bytes */$totalLength\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(headers.toByteArray(StandardCharsets.UTF_8))
                output.flush()
                return
            }

            val start = byteRange?.first ?: 0L
            val end = byteRange?.last ?: (totalLength - 1L)
            val sendLength = if (totalLength >= 0L) (end - start + 1L).coerceAtLeast(0L) else -1L
            val isPartial = byteRange != null

            val asciiFallback = (resolved.asciiFallbackName ?: resolved.fileName)
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('_')
                .ifBlank { "download" }
            val utf8Encoded = URLEncoder.encode(resolved.fileName, StandardCharsets.UTF_8.name())
                .replace("+", "%20")

            val headers = buildString {
                append(if (isPartial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Content-Type: ${sanitizeHeaderValue(resolved.mimeType)}\r\n")
                if (totalLength >= 0L) {
                    append("Accept-Ranges: bytes\r\n")
                }
                if (isPartial) {
                    append("Content-Range: bytes $start-$end/$totalLength\r\n")
                }
                if (sendLength >= 0L) {
                    append("Content-Length: $sendLength\r\n")
                }
                append("Content-Disposition: attachment; filename=\"$asciiFallback\"; filename*=UTF-8''$utf8Encoded\r\n")
                append("X-Content-Type-Options: nosniff\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
            output.write(headers.toByteArray(StandardCharsets.UTF_8))

            if (!headOnly) {
                if (start > 0L) {
                    skipFully(stream, start)
                }
                val buf = ByteArray(64 * 1024)
                var remaining = if (sendLength >= 0L) sendLength else Long.MAX_VALUE
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = stream.read(buf, 0, toRead)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    if (sendLength >= 0L) {
                        remaining -= read
                    }
                }
                // Count completed full/ending downloads cleanly
                if (!isPartial || start == 0L) {
                    resolver.onDownloaded(token, childIndex)
                    resolver.onLog(
                        LogCategory.NET,
                        "URL DL完了: ${resolved.fileName} (${MediaStoreHelper.formatBytes(totalLength.coerceAtLeast(0L))})"
                    )
                }
            }
            output.flush()
        }
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val discard = ByteArray(8192)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = input.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
                if (read <= 0) break
                remaining -= read
            }
        }
    }

    private fun sendHtml(output: OutputStream, code: Int, status: String, html: String, headOnly: Boolean) {
        val body = html.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $code $status\r\n")
            append("Content-Type: text/html; charset=UTF-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.UTF_8))
        if (!headOnly) {
            output.write(body)
        }
        output.flush()
    }

    private fun sendSimpleError(output: OutputStream, code: Int, status: String, message: String, headOnly: Boolean) {
        val html = """
            <!doctype html>
            <html lang="ja"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>P2P共有 - $code</title>
            <style>body{font-family:system-ui,-apple-system,sans-serif;background:#f2f5f8;color:#0f1b26;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;padding:16px}.card{background:#fff;border:1px solid #ced8e2;border-radius:18px;padding:28px;max-width:420px;width:100%;text-align:center}h1{margin:0 0 8px;font-size:22px}p{margin:0;color:#4a5d6e;font-size:14px}</style>
            </head><body><div class="card"><h1>$code $status</h1><p>${escapeHtml(message)}</p></div></body></html>
        """.trimIndent()
        sendHtml(output, code, status, html, headOnly)
    }

    private fun renderIndexHtml(): String {
        return """
            <!doctype html>
            <html lang="ja"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>P2P共有 リンクサーバー</title>
            <style>body{font-family:system-ui,-apple-system,sans-serif;background:#f2f5f8;color:#0f1b26;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;padding:16px}.card{background:#fff;border:1px solid #ced8e2;border-radius:20px;padding:28px;max-width:440px;width:100%}h1{margin:0 0 8px;font-size:20px;color:#008f81}p{margin:0;color:#4a5d6e;font-size:14px;line-height:1.6}</style>
            </head><body><div class="card"><h1>P2P共有 リンクサーバー稼働中</h1><p>共有されたURL（/s/...）を開くと、このアプリがインストールされていなくてもブラウザから直接ファイルやテキストを受け取れます。</p></div></body></html>
        """.trimIndent()
    }

    private fun renderSharePageHtml(record: SharedLinkRecord): String {
        val safeTitle = escapeHtml(record.title)
        val safeFile = escapeHtml(record.fileName)
        val sizeText = MediaStoreHelper.formatBytes(record.sizeBytes)
        val expiresText = record.expiresAtMs?.let {
            SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()).format(Date(it))
        } ?: "無期限（サーバー稼働中）"

        val bodySection = when (record.sourceType) {
            LinkSourceType.FOLDER -> {
                val rows = record.bundleChildren.joinToString("\n") { child ->
                    val name = escapeHtml(child.displayName)
                    val sz = MediaStoreHelper.formatBytes(child.sizeBytes)
                    """<a class="row" href="/d/${record.token}/${child.index}"><span class="fname">$name</span><span class="meta">$sz · DL</span></a>"""
                }
                """<p class="desc">${record.bundleChildren.size} 件のファイル</p><div class="list">$rows</div>"""
            }
            LinkSourceType.TEXT -> {
                val safeText = escapeHtml(record.textContent.orEmpty())
                """<pre class="textbox">$safeText</pre><a class="btn" href="/d/${record.token}">テキストファイルとして保存 ($safeFile)</a>"""
            }
            LinkSourceType.APP_APK -> renderAppSectionHtml(record, safeFile, sizeText)
            LinkSourceType.FILE -> {
                """<div class="meta-line">ファイル名: $safeFile</div><div class="meta-line">サイズ: $sizeText</div><a class="btn" href="/d/${record.token}">ダウンロード</a>"""
            }
        }

        return """
            <!doctype html>
            <html lang="ja">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>$safeTitle - P2P共有</title>
              <style>
                body{font-family:system-ui,-apple-system,sans-serif;background:#f2f5f8;color:#0f1b26;margin:0;padding:20px;display:flex;justify-content:center}
                .card{background:#fff;border:1px solid #ced8e2;border-radius:20px;padding:24px;max-width:520px;width:100%;box-shadow:0 8px 24px rgba(16,35,52,0.06)}
                .badge{display:inline-block;background:#cff5ef;color:#003831;font-size:12px;font-weight:700;padding:4px 10px;border-radius:999px;margin-bottom:10px}
                .badge.warn{background:#fef0d1;color:#452400;margin-left:6px}
                h1{margin:0 0 8px;font-size:20px;word-break:break-word}
                h2{margin:18px 0 8px;font-size:14px;color:#0f1b26}
                .meta-line,.desc{font-size:13px;color:#4a5d6e;margin:4px 0}
                .note{background:#fef0d1;color:#452400;padding:12px;border-radius:12px;font-size:12px;margin:12px 0;line-height:1.6}
                .info{background:#eef4f9;color:#1b344b;padding:12px;border-radius:12px;font-size:12px;margin:12px 0;line-height:1.6}
                .btn{display:block;text-align:center;background:#008f81;color:#fff;text-decoration:none;font-weight:700;font-size:15px;padding:13px 16px;border-radius:14px;margin-top:16px}
                .btn.secondary{background:#102334;margin-top:10px}
                .textbox{background:#f2f5f8;border:1px solid #dce4ec;border-radius:12px;padding:14px;white-space:pre-wrap;word-break:break-word;font-family:ui-monospace,monospace;font-size:13px;max-height:360px;overflow:auto}
                .list{display:flex;flex-direction:column;gap:8px;margin-top:8px}
                .row{display:flex;justify-content:space-between;align-items:center;gap:12px;text-decoration:none;color:#0f1b26;background:#f2f5f8;border:1px solid #dce4ec;border-radius:12px;padding:11px 14px}
                .fname{font-size:13px;font-weight:600;word-break:break-all}
                .meta{font-size:12px;color:#008f81;font-weight:700;white-space:nowrap}
                .footer{margin-top:18px;padding-top:12px;border-top:1px solid #e8eef4;font-size:11px;color:#4a5d6e}
              </style>
            </head>
            <body>
              <div class="card">
                <div><span class="badge">${escapeHtml(record.sourceType.labelJa)}</span>${
                    when {
                        record.isMergedSingleApk -> "<span class=\"badge\">単体APK統合済</span>"
                        record.isSplitApk -> "<span class=\"badge warn\">分割APK (.apks)</span>"
                        else -> ""
                    }
                }</div>
                <h1>$safeTitle</h1>
                $bodySection
                <div class="footer">有効期限: ${escapeHtml(expiresText)} · P2P共有</div>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun renderAppSectionHtml(
        record: SharedLinkRecord,
        safeFile: String,
        sizeText: String
    ): String {
        val abiText = if (record.supportedAbis.isEmpty()) {
            "ユニバーサル（CPU非依存）"
        } else {
            record.supportedAbis.joinToString(", ")
        }
        val minSdkText = InstalledAppsAndFolderHelper.androidVersionLabel(record.minSdkVersion)
        val targetSdkText = InstalledAppsAndFolderHelper.androidVersionLabel(record.targetSdkVersion)

        val metaBlock = buildString {
            record.packageName?.let { append("<div class=\"meta-line\">パッケージ: ${escapeHtml(it)}</div>") }
            record.appVersion?.let { append("<div class=\"meta-line\">バージョン: ${escapeHtml(it)}</div>") }
            append("<div class=\"meta-line\">必要OS: ${escapeHtml(minSdkText)} 以上</div>")
            if (record.targetSdkVersion > 0) {
                append("<div class=\"meta-line\">対象SDK: ${escapeHtml(targetSdkText)}</div>")
            }
            append("<div class=\"meta-line\">対応CPU: ${escapeHtml(abiText)}</div>")
            append("<div class=\"meta-line\">サイズ: $sizeText</div>")
        }

        val warnings = buildString {
            if (record.isMergedSingleApk) {
                append(
                    "<div class=\"info\"><strong>単体APKに統合済み：</strong>全${record.apkParts.size}個の分割APKを1つの<code>.apk</code>にまとめてローカル証明書で再署名しました。そのままタップしてインストールできます（公式版が既に入っている場合は署名違いのため先に削除が必要です）。</div>"
                )
            } else if (record.isSplitApk) {
                append(
                    "<div class=\"note\"><strong>分割APKアプリです：</strong>統合に失敗したため<code>.apks</code>形式で共有しています。Google Playからインストールするか、Split APKインストーラー／<code>adb install-multiple</code>で導入してください。</div>"
                )
            }
            if (record.is32BitOnly) {
                append(
                    "<div class=\"note\"><strong>32bit専用アプリです：</strong>64bit専用スマホ（Pixel 7以降など）ではインストールできない場合があります。</div>"
                )
            }
            if (record.isLegacyTargetSdk) {
                append(
                    "<div class=\"note\"><strong>古い対象SDK（API ${record.targetSdkVersion}）：</strong>Android 14以降ではセキュリティ制限でインストールがブロックされます。</div>"
                )
            }
        }

        val playBtn = record.playStoreUrl?.let { url ->
            if (url.startsWith("https://play.google.com/")) {
                val playPrimary = record.isSplitApk && !record.isMergedSingleApk
                """<a class="btn${if (playPrimary) "" else " secondary"}" href="${escapeHtml(url)}" rel="noopener noreferrer">Google Playで開く${if (playPrimary) "（推奨）" else ""}</a>"""
            } else ""
        }.orEmpty()

        val primaryDownloadBtn = when {
            record.isMergedSingleApk && !record.bundleCacheFilePath.isNullOrBlank() ->
                """<a class="btn" href="/d/${record.token}">APKをダウンロード（統合済・そのままインストール可）</a>"""
            record.isSplitApk && !record.bundleCacheFilePath.isNullOrBlank() ->
                """<a class="btn secondary" href="/d/${record.token}">.apks バンドルをダウンロード（全${record.apkParts.size}個）</a>"""
            else ->
                """<a class="btn" href="/d/${record.token}">APKをダウンロード ($safeFile)</a>"""
        }

        val splitListHtml = if (record.isSplitApk && record.apkParts.isNotEmpty()) {
            val rows = record.apkParts.joinToString("\n") { part ->
                val pName = escapeHtml(part.fileName)
                val pSize = MediaStoreHelper.formatBytes(part.sizeBytes)
                """<a class="row" href="/d/${record.token}/${part.index}"><span class="fname">$pName</span><span class="meta">$pSize · DL</span></a>"""
            }
            """<h2>個別APKファイル（adb install-multiple用）</h2><div class="list">$rows</div>"""
        } else {
            """<div class="info">インストールに失敗する場合は、受信側端末に同じアプリ（署名違い・新しいバージョン）が既に入っていないかご確認ください。</div>"""
        }

        return if (record.isSplitApk && !record.isMergedSingleApk) {
            "$metaBlock$warnings$playBtn$primaryDownloadBtn$splitListHtml"
        } else {
            "$metaBlock$warnings$primaryDownloadBtn$playBtn$splitListHtml"
        }
    }

    companion object {
        const val DEFAULT_HTTP_PORT = 8766
        private val TOKEN_REGEX = Regex("^[A-Za-z0-9_-]{16,64}$")
        private val RANGE_REGEX = Regex("^bytes=(\\d*)-(\\d*)$")
        private val secureRandom = SecureRandom()
        private const val TOKEN_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        fun generateToken(): String {
            val bytes = ByteArray(22)
            secureRandom.nextBytes(bytes)
            return buildString(22) {
                for (b in bytes) {
                    append(TOKEN_ALPHABET[(b.toInt() and 0xFF) % TOKEN_ALPHABET.length])
                }
            }
        }

        fun isValidToken(token: String): Boolean = TOKEN_REGEX.matches(token)

        fun parseByteRange(rangeHeader: String?, totalLength: Long): LongRange? {
            if (rangeHeader.isNullOrBlank() || totalLength <= 0L) return null
            val match = RANGE_REGEX.matchEntire(rangeHeader.trim()) ?: return null
            val startStr = match.groupValues[1]
            val endStr = match.groupValues[2]
            if (startStr.isEmpty() && endStr.isEmpty()) return null
            return if (startStr.isEmpty()) {
                val suffix = endStr.toLongOrNull() ?: return null
                if (suffix <= 0L) return null
                val start = (totalLength - suffix).coerceAtLeast(0L)
                start..(totalLength - 1L)
            } else {
                val start = startStr.toLongOrNull() ?: return null
                val end = if (endStr.isEmpty()) totalLength - 1L else endStr.toLongOrNull() ?: return null
                if (start < 0L || start >= totalLength || end < start) return null
                start..minOf(end, totalLength - 1L)
            }
        }

        fun escapeHtml(raw: String): String {
            return raw
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;")
        }

        private fun sanitizeHeaderValue(raw: String): String {
            return raw.replace(Regex("[\\r\\n]"), "").ifBlank { "application/octet-stream" }
        }
    }
}

class AndroidLinkPayloadResolver(
    private val context: Context
) : LinkPayloadResolver {

    override fun lookup(token: String): SharedLinkRecord? {
        return P2pRepository.findLink(token)
    }

    override fun openPayload(record: SharedLinkRecord, childIndex: Int?): ResolvedStream? {
        return try {
            when {
                // Individual split APK part download (/d/<token>/<partIndex>)
                record.sourceType == LinkSourceType.APP_APK && childIndex != null -> {
                    val part = record.apkParts.getOrNull(childIndex) ?: return null
                    val file = File(part.filePath)
                    if (!file.exists() || !file.canRead()) return null
                    ResolvedStream(
                        inputStream = FileInputStream(file),
                        contentLength = file.length(),
                        fileName = part.fileName,
                        mimeType = "application/vnd.android.package-archive",
                        asciiFallbackName = part.fileName
                    )
                }
                // Folder bundle child download
                record.sourceType == LinkSourceType.FOLDER && childIndex != null -> {
                    val child = record.bundleChildren.getOrNull(childIndex) ?: return null
                    val uri = Uri.parse(child.uriString)
                    val stream = context.contentResolver.openInputStream(uri) ?: return null
                    val safeName = P2pProtocol.sanitizeFileName(child.displayName.substringAfterLast('/'))
                    ResolvedStream(stream, child.sizeBytes, safeName, child.mimeType)
                }
                // Text note download
                record.sourceType == LinkSourceType.TEXT && record.textContent != null -> {
                    val bytes = record.textContent.toByteArray(StandardCharsets.UTF_8)
                    ResolvedStream(
                        ByteArrayInputStream(bytes),
                        bytes.size.toLong(),
                        record.fileName,
                        "text/plain; charset=UTF-8"
                    )
                }
                // Merged standalone APK or fallback .apks bundle download
                record.sourceType == LinkSourceType.APP_APK && !record.bundleCacheFilePath.isNullOrBlank() -> {
                    val file = File(record.bundleCacheFilePath)
                    if (!file.exists() || !file.canRead()) return null
                    val safeAsciiPkg = (record.packageName ?: "app").replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val safeAsciiVer = (record.appVersion ?: "1.0").replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val isMergedApk = record.isMergedSingleApk
                    ResolvedStream(
                        inputStream = FileInputStream(file),
                        contentLength = file.length(),
                        fileName = record.fileName,
                        mimeType = if (isMergedApk) "application/vnd.android.package-archive" else "application/octet-stream",
                        asciiFallbackName = if (isMergedApk) "${safeAsciiPkg}_$safeAsciiVer.apk" else "${safeAsciiPkg}_$safeAsciiVer.apks"
                    )
                }
                // Single APK download
                record.sourceType == LinkSourceType.APP_APK && !record.localFilePath.isNullOrBlank() -> {
                    val file = File(record.localFilePath)
                    if (!file.exists() || !file.canRead()) return null
                    val safeAsciiPkg = (record.packageName ?: "app").replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val safeAsciiVer = (record.appVersion ?: "1.0").replace(Regex("[^A-Za-z0-9._-]"), "_")
                    ResolvedStream(
                        inputStream = FileInputStream(file),
                        contentLength = file.length(),
                        fileName = record.fileName,
                        mimeType = "application/vnd.android.package-archive",
                        asciiFallbackName = "${safeAsciiPkg}_$safeAsciiVer.apk"
                    )
                }
                !record.contentUriString.isNullOrBlank() -> {
                    val uri = Uri.parse(record.contentUriString)
                    val stream = context.contentResolver.openInputStream(uri) ?: return null
                    val size = if (record.sizeBytes > 0L) record.sizeBytes else -1L
                    ResolvedStream(stream, size, record.fileName, record.mimeType)
                }
                !record.localFilePath.isNullOrBlank() -> {
                    val file = File(record.localFilePath)
                    if (!file.exists() || !file.canRead()) return null
                    ResolvedStream(
                        FileInputStream(file),
                        file.length(),
                        record.fileName,
                        record.mimeType
                    )
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun onDownloaded(token: String, childIndex: Int?) {
        P2pRepository.incrementLinkDownloadCount(token)
    }

    override fun onLog(category: LogCategory, message: String) {
        P2pRepository.appendLog(category, LogDirection.SYS, message)
    }
}
