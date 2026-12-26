package com.example.p2p

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileOutputStream

data class SaveResult(
    val uriString: String,
    val displayLocation: String
)

data class PickedFileData(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray
)

object MediaStoreHelper {

    fun saveToDownloads(
        context: Context,
        fileName: String,
        mimeType: String,
        data: ByteArray
    ): Result<SaveResult> = runCatching {
        val safeName = P2pProtocol.sanitizeFileName(fileName)
        val resolvedMime = resolveMimeType(safeName, mimeType)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, resolvedMime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStoreへの保存先を作成できませんでした")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(data)
                    out.flush()
                } ?: throw IllegalStateException("出力ストリームを開けませんでした")

                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
                SaveResult(
                    uriString = uri.toString(),
                    displayLocation = "Download/$safeName"
                )
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.filesDir, "downloads")
            if (!dir.exists()) dir.mkdirs()
            val targetFile = uniqueFile(dir, safeName)
            FileOutputStream(targetFile).use { out ->
                out.write(data)
                out.flush()
            }
            SaveResult(
                uriString = Uri.fromFile(targetFile).toString(),
                displayLocation = "Downloads/${targetFile.name}"
            )
        }
    }

    fun readPickedFile(context: Context, uri: Uri): Result<PickedFileData> = runCatching {
        val resolver = context.contentResolver
        var displayName = "shared_file"
        var reportedSize = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        reportedSize = cursor.getLong(sizeIdx)
                    }
                }
            }
        if (reportedSize > P2pProtocol.MAX_FILE_SIZE_BYTES) {
            throw IllegalArgumentException("ファイルサイズが大きすぎます（上限20MB）")
        }
        val bytes = resolver.openInputStream(uri)?.use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                total += n
                if (total > P2pProtocol.MAX_FILE_SIZE_BYTES) {
                    throw IllegalArgumentException("ファイルサイズが大きすぎます（上限20MB）")
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: throw IllegalStateException("ファイルを読み込めませんでした")

        val safeName = P2pProtocol.sanitizeFileName(displayName)
        val mime = resolveMimeType(safeName, resolver.getType(uri))
        PickedFileData(fileName = safeName, mimeType = mime, bytes = bytes)
    }

    fun openSavedUri(context: Context, uriString: String, mimeType: String): Boolean {
        return try {
            val uri = Uri.parse(uriString)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun shareText(context: Context, text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(intent, "テキストを共有").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "${bytes} B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format("%.2f MB", mb)
    }

    private fun resolveMimeType(fileName: String, candidate: String?): String {
        if (!candidate.isNullOrBlank() && candidate != "application/octet-stream") {
            return candidate
        }
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty()) {
            when (ext) {
                "apk" -> return "application/vnd.android.package-archive"
                "apks", "xapk" -> return "application/octet-stream"
                "txt", "log", "md" -> return "text/plain"
            }
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return "application/octet-stream"
    }

    private fun uniqueFile(dir: File, name: String): File {
        val candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            val numbered = File(dir, "${base}_$i$ext")
            if (!numbered.exists()) return numbered
            i++
        }
    }
}
