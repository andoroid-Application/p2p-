package com.example.p2p

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object InstalledAppsAndFolderHelper {

    private const val MAX_BUNDLE_FILES = 200
    private const val APKS_CACHE_DIR = "apks_bundles"
    private val KNOWN_ABIS = listOf("arm64-v8a", "armeabi-v7a", "armeabi", "x86_64", "x86")

    fun getLocalIpv4Addresses(): List<String> {
        val results = mutableListOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                for (addr in addrs) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (!ip.startsWith("169.254.")) {
                            results.add(ip)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return results.distinct().sortedBy { ip ->
            when {
                ip.startsWith("192.168.") -> 0
                ip.startsWith("10.") -> 1
                ip.startsWith("172.") -> 2
                else -> 3
            }
        }
    }

    @Suppress("DEPRECATION")
    fun queryInstalledApps(
        context: Context,
        includeSystemApps: Boolean
    ): List<InstalledAppItem> {
        val pm = context.packageManager
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
            addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            pm.queryIntentActivities(intent, 0)
        }

        val seenPackages = mutableSetOf<String>()
        val items = mutableListOf<InstalledAppItem>()
        for (ri in resolveInfos) {
            val appInfo = ri.activityInfo?.applicationInfo ?: continue
            val pkg = appInfo.packageName ?: continue
            if (!seenPackages.add(pkg)) continue

            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystem && !includeSystemApps) continue

            val baseApkPath = appInfo.sourceDir ?: continue
            val baseFile = File(baseApkPath)
            val baseSize = if (baseFile.exists() && baseFile.canRead()) baseFile.length() else 0L

            val parts = mutableListOf<ApkPartEntry>()
            parts.add(
                ApkPartEntry(
                    index = 0,
                    fileName = "base.apk",
                    filePath = baseApkPath,
                    sizeBytes = baseSize
                )
            )
            val splitDirs = appInfo.splitSourceDirs.orEmpty()
            for (splitPath in splitDirs) {
                val sf = File(splitPath)
                if (!sf.exists() || !sf.canRead()) continue
                val cleanName = P2pProtocol.sanitizeFileName(sf.name.ifBlank { "split_${parts.size}.apk" })
                    .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
                parts.add(
                    ApkPartEntry(
                        index = parts.size,
                        fileName = cleanName,
                        filePath = splitPath,
                        sizeBytes = sf.length()
                    )
                )
            }

            val isSplit = splitDirs.isNotEmpty()
            val totalSize = parts.sumOf { it.sizeBytes }
            val minSdk = appInfo.minSdkVersion
            val targetSdk = appInfo.targetSdkVersion
            val abis = detectSupportedAbis(parts.map { it.filePath })

            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
            val versionName = runCatching {
                val pInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    pm.getPackageInfo(pkg, 0)
                }
                pInfo.versionName ?: "1.0"
            }.getOrDefault("—")

            val iconBmp = runCatching {
                val drawable = ri.loadIcon(pm)
                drawableToBitmap(drawable, 96)
            }.getOrNull()

            items.add(
                InstalledAppItem(
                    label = label,
                    packageName = pkg,
                    versionName = versionName,
                    apkPath = baseApkPath,
                    apkSizeBytes = baseSize,
                    totalApkSizeBytes = totalSize,
                    isSystemApp = isSystem,
                    isSplitApk = isSplit,
                    minSdkVersion = minSdk,
                    targetSdkVersion = targetSdk,
                    supportedAbis = abis,
                    apkParts = parts,
                    iconBitmap = iconBmp
                )
            )
        }

        return items.sortedWith(
            compareBy<InstalledAppItem> { it.isSystemApp }
                .thenBy { it.label.lowercase() }
        )
    }

    /**
     * Scans APK zip entries for native lib/<abi>/ directories across base and split APKs.
     * An empty list means pure Java/Kotlin (architecture-independent).
     */
    fun detectSupportedAbis(apkPaths: List<String>): List<String> {
        val found = linkedSetOf<String>()
        for (path in apkPaths) {
            val file = File(path)
            if (!file.exists() || !file.canRead()) continue
            runCatching {
                ZipFile(file).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val name = entries.nextElement().name
                        if (name.startsWith("lib/")) {
                            val abi = name.substringAfter("lib/").substringBefore('/')
                            if (abi in KNOWN_ABIS) {
                                found.add(abi)
                            }
                        }
                    }
                }
            }
        }
        return KNOWN_ABIS.filter { it in found }
    }

    /**
     * Packs base.apk + all split APKs into a single STORED (uncompressed) .apks ZIP bundle
     * so APK signatures remain intact and Content-Length is exact for reliable HTTP downloads.
     */
    fun createApksBundleFile(
        context: Context,
        token: String,
        parts: List<ApkPartEntry>
    ): Result<File> = runCatching {
        require(parts.isNotEmpty()) { "APKファイルが見つかりません" }
        val safeToken = token.replace(Regex("[^A-Za-z0-9_-]"), "")
        val cacheRoot = File(context.cacheDir, APKS_CACHE_DIR)
        if (!cacheRoot.exists()) cacheRoot.mkdirs()
        val outFile = File(cacheRoot, "$safeToken.apks")

        try {
            val usedNames = mutableSetOf<String>()
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile), 64 * 1024)).use { zos ->
                zos.setLevel(0)
                for (part in parts) {
                    val src = File(part.filePath)
                    if (!src.exists() || !src.canRead()) continue

                    var entryName = P2pProtocol.sanitizeFileName(part.fileName)
                        .replace("/", "_")
                        .replace("\\", "_")
                    if (!entryName.endsWith(".apk", ignoreCase = true)) {
                        entryName += ".apk"
                    }
                    if (!usedNames.add(entryName)) {
                        entryName = "${part.index}_$entryName"
                        usedNames.add(entryName)
                    }

                    val crc = computeCrc32(src)
                    val entry = ZipEntry(entryName).apply {
                        method = ZipEntry.STORED
                        size = src.length()
                        compressedSize = src.length()
                        this.crc = crc
                    }
                    zos.putNextEntry(entry)
                    FileInputStream(src).use { fis ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = fis.read(buf)
                            if (n <= 0) break
                            zos.write(buf, 0, n)
                        }
                    }
                    zos.closeEntry()
                }
            }
            outFile
        } catch (e: Exception) {
            if (outFile.exists()) outFile.delete()
            throw e
        }
    }

    fun deleteTempBundleIfExists(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            val f = File(path)
            if (f.exists() && f.parentFile?.name == APKS_CACHE_DIR) {
                f.delete()
            }
        }
    }

    fun cleanupAllTempBundles(context: Context) {
        runCatching {
            val dir = File(context.cacheDir, APKS_CACHE_DIR)
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    private fun computeCrc32(file: File): Long {
        val crc = CRC32()
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                crc.update(buf, 0, n)
            }
        }
        return crc.value
    }

    fun androidVersionLabel(sdkInt: Int): String {
        return when (sdkInt) {
            0 -> "不明"
            21 -> "Android 5.0 (API 21)"
            22 -> "Android 5.1 (API 22)"
            23 -> "Android 6.0 (API 23)"
            24 -> "Android 7.0 (API 24)"
            25 -> "Android 7.1 (API 25)"
            26 -> "Android 8.0 (API 26)"
            27 -> "Android 8.1 (API 27)"
            28 -> "Android 9 (API 28)"
            29 -> "Android 10 (API 29)"
            30 -> "Android 11 (API 30)"
            31 -> "Android 12 (API 31)"
            32 -> "Android 12L (API 32)"
            33 -> "Android 13 (API 33)"
            34 -> "Android 14 (API 34)"
            35 -> "Android 15 (API 35)"
            36 -> "Android 16 (API 36)"
            37 -> "Android 17 (API 37)"
            else -> "API $sdkInt"
        }
    }

    fun getTreeDisplayName(context: Context, treeUri: Uri): String {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    return cursor.getString(0)
                }
            }
            docId.substringAfterLast(':').substringAfterLast('/').ifBlank { "共有フォルダ" }
        } catch (_: Exception) {
            "共有フォルダ"
        }
    }

    fun listFolderChildren(context: Context, treeUri: Uri): List<BundleChildEntry> {
        val result = mutableListOf<BundleChildEntry>()
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            return emptyList()
        }
        collectFilesRecursive(
            context = context,
            treeUri = treeUri,
            parentDocId = rootDocId,
            prefix = "",
            depth = 0,
            maxDepth = 2,
            out = result
        )
        return result
    }

    private fun collectFilesRecursive(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        prefix: String,
        depth: Int,
        maxDepth: Int,
        out: MutableList<BundleChildEntry>
    ) {
        if (out.size >= MAX_BUNDLE_FILES || depth > maxDepth) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        try {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext() && out.size < MAX_BUNDLE_FILES) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: docId
                    val mime = cursor.getString(2) ?: "application/octet-stream"
                    val size = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                    val displayPath = if (prefix.isEmpty()) name else "$prefix/$name"
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        collectFilesRecursive(
                            context, treeUri, docId, displayPath, depth + 1, maxDepth, out
                        )
                    } else {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        out.add(
                            BundleChildEntry(
                                index = out.size,
                                displayName = displayPath,
                                mimeType = mime,
                                sizeBytes = size,
                                uriString = fileUri.toString()
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return Bitmap.createScaledBitmap(drawable.bitmap, sizePx, sizePx, true)
        }
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }
}
