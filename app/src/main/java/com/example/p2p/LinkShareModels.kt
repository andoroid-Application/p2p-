package com.example.p2p

import android.graphics.Bitmap
import android.net.Uri

enum class LinkSourceType(val labelJa: String) {
    FILE("ファイル"),
    FOLDER("フォルダ"),
    APP_APK("アプリ"),
    TEXT("テキスト")
}

enum class LinkExpiryOption(val labelJa: String, val durationMs: Long?) {
    ONE_HOUR("1時間", 60 * 60 * 1_000L),
    ONE_DAY("24時間", 24 * 60 * 60 * 1_000L),
    UNLIMITED("無期限", null)
}

data class BundleChildEntry(
    val index: Int,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val uriString: String
)

data class ApkPartEntry(
    val index: Int,
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long
)

data class SharedLinkRecord(
    val token: String,
    val title: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sourceType: LinkSourceType,
    val createdAtMs: Long,
    val expiresAtMs: Long?,
    val downloadCount: Int = 0,
    val contentUriString: String? = null,
    val localFilePath: String? = null,
    val bundleCacheFilePath: String? = null,
    val textContent: String? = null,
    val packageName: String? = null,
    val appVersion: String? = null,
    val isSplitApk: Boolean = false,
    val isMergedSingleApk: Boolean = false,
    val minSdkVersion: Int = 0,
    val targetSdkVersion: Int = 0,
    val supportedAbis: List<String> = emptyList(),
    val apkParts: List<ApkPartEntry> = emptyList(),
    val playStoreUrl: String? = null,
    val bundleChildren: List<BundleChildEntry> = emptyList()
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
        val exp = expiresAtMs ?: return false
        return nowMs > exp
    }

    val is32BitOnly: Boolean
        get() = supportedAbis.isNotEmpty() &&
            supportedAbis.none { it == "arm64-v8a" || it == "x86_64" }

    val isLegacyTargetSdk: Boolean
        get() = targetSdkVersion in 1..22
}

data class InstalledAppItem(
    val label: String,
    val packageName: String,
    val versionName: String,
    val apkPath: String,
    val apkSizeBytes: Long,
    val totalApkSizeBytes: Long,
    val isSystemApp: Boolean,
    val isSplitApk: Boolean,
    val minSdkVersion: Int,
    val targetSdkVersion: Int,
    val supportedAbis: List<String>,
    val apkParts: List<ApkPartEntry>,
    val iconBitmap: Bitmap?
) {
    val playStoreUrl: String
        get() = "https://play.google.com/store/apps/details?id=$packageName"

    val is32BitOnly: Boolean
        get() = supportedAbis.isNotEmpty() &&
            supportedAbis.none { it == "arm64-v8a" || it == "x86_64" }

    val isLegacyTargetSdk: Boolean
        get() = targetSdkVersion in 1..22
}

data class LinkServerState(
    val isRunning: Boolean = false,
    val port: Int = LinkShareHttpServer.DEFAULT_HTTP_PORT,
    val primaryHost: String = P2pProtocol.DEFAULT_HOST,
    val localIpAddresses: List<String> = emptyList(),
    val selectedExpiry: LinkExpiryOption = LinkExpiryOption.ONE_DAY,
    val links: List<SharedLinkRecord> = emptyList(),
    val lastError: String? = null
) {
    val baseUrl: String
        get() = "http://$primaryHost:$port"

    fun pageUrl(token: String): String = "$baseUrl/s/$token"
    fun downloadUrl(token: String): String = "$baseUrl/d/$token"
    fun childDownloadUrl(token: String, index: Int): String = "$baseUrl/d/$token/$index"
}

fun SharedLinkRecord.hasLocalUri(): Boolean {
    return !contentUriString.isNullOrBlank() && runCatching { Uri.parse(contentUriString) }.isSuccess
}
