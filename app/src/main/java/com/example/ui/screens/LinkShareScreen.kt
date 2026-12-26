package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PermMedia
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TextSnippet
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.p2p.LinkExpiryOption
import com.example.p2p.LinkServerState
import com.example.p2p.LinkSourceType
import com.example.p2p.MediaStoreHelper
import com.example.p2p.SharedLinkRecord
import com.example.ui.theme.MonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LinkShareScreen(
    linkState: LinkServerState,
    onToggleServer: () -> Unit,
    onRefreshAddresses: () -> Unit,
    onSelectHost: (String) -> Unit,
    onSelectExpiry: (LinkExpiryOption) -> Unit,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onPickMedia: () -> Unit,
    onOpenAppPicker: () -> Unit,
    onCopyUrl: (String) -> Unit,
    onShareUrl: (String) -> Unit,
    onSendUrlToP2p: (url: String, title: String) -> Unit,
    onOpenUrlInBrowser: (String) -> Unit,
    onRevokeLink: (String) -> Unit,
    onClearAllLinks: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Embedded HTTP server status card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (linkState.isRunning) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Public,
                                        contentDescription = null,
                                        tint = if (linkState.isRunning) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Column {
                                Text(
                                    text = "ブラウザ共有URLサーバー",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = if (linkState.isRunning) "稼働中 · アプリ不要で受信可" else "停止中 · URL作成で自動起動",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = linkState.isRunning,
                            onCheckedChange = { onToggleServer() },
                            modifier = Modifier.testTag("link_server_switch")
                        )
                    }

                    // Active base URL + refresh
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = linkState.baseUrl,
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (linkState.isRunning) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onRefreshAddresses,
                                modifier = Modifier.testTag("refresh_ip_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "IPアドレスを更新",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    if (linkState.localIpAddresses.size > 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "IP",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            linkState.localIpAddresses.forEach { ip ->
                                FilterChip(
                                    selected = linkState.primaryHost == ip,
                                    onClick = { onSelectHost(ip) },
                                    label = { Text(ip, fontFamily = MonoFontFamily) }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "有効期限",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LinkExpiryOption.entries.forEach { opt ->
                            FilterChip(
                                selected = linkState.selectedExpiry == opt,
                                onClick = { onSelectExpiry(opt) },
                                label = { Text(opt.labelJa) }
                            )
                        }
                    }

                    linkState.lastError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        // Action tiles grid
        item {
            Text(
                text = "URLリンクを作成",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 2.dp)
            )
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickCreateTile(
                        title = "すべてのファイル",
                        subtitle = "複数選択してURL化",
                        icon = Icons.Rounded.Description,
                        onClick = onPickFiles,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("create_link_files_button")
                    )
                    QuickCreateTile(
                        title = "フォルダごと",
                        subtitle = "一覧URLを作成",
                        icon = Icons.Rounded.FolderOpen,
                        onClick = onPickFolder,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("create_link_folder_button")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickCreateTile(
                        title = "画像・動画",
                        subtitle = "フォトピッカーから",
                        icon = Icons.Rounded.PermMedia,
                        onClick = onPickMedia,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("create_link_media_button")
                    )
                    QuickCreateTile(
                        title = "端末のアプリ",
                        subtitle = "APK / PlayストアURL",
                        icon = Icons.Rounded.Android,
                        onClick = onOpenAppPicker,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("create_link_app_button")
                    )
                }
            }
        }

        // Issued URL list header
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "発行済みリンク ${linkState.links.size}件",
                    style = MaterialTheme.typography.titleMedium
                )
                if (linkState.links.isNotEmpty()) {
                    TextButton(
                        onClick = onClearAllLinks,
                        modifier = Modifier.testTag("clear_all_links_button")
                    ) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("すべて停止")
                    }
                }
            }
        }

        if (linkState.links.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "まだURLリンクはありません",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "上のボタンからファイル・フォルダ・画像・アプリを選ぶと、同じWi-Fi／ネットワーク上の誰でもブラウザだけで受け取れる共有URLが発行されます。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(linkState.links, key = { it.token }) { link ->
                val pageUrl = linkState.pageUrl(link.token)
                SharedLinkCard(
                    link = link,
                    pageUrl = pageUrl,
                    onCopyUrl = { onCopyUrl(pageUrl) },
                    onShareUrl = { onShareUrl(pageUrl) },
                    onSendUrlToP2p = { onSendUrlToP2p(pageUrl, link.title) },
                    onOpenInBrowser = { onOpenUrlInBrowser(pageUrl) },
                    onRevoke = { onRevokeLink(link.token) }
                )
            }
        }
    }
}

@Composable
private fun QuickCreateTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SharedLinkCard(
    link: SharedLinkRecord,
    pageUrl: String,
    onCopyUrl: () -> Unit,
    onShareUrl: () -> Unit,
    onSendUrlToP2p: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onRevoke: () -> Unit
) {
    val icon = when (link.sourceType) {
        LinkSourceType.FILE -> Icons.Rounded.Description
        LinkSourceType.FOLDER -> Icons.Rounded.FolderOpen
        LinkSourceType.APP_APK -> Icons.Rounded.Android
        LinkSourceType.TEXT -> Icons.Rounded.TextSnippet
    }
    val expiryLabel = link.expiresAtMs?.let {
        val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.getDefault())
        "〜${fmt.format(Date(it))}"
    } ?: "無期限"

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("shared_link_card"),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = link.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(link.sourceType.labelJa)
                            if (link.sourceType == LinkSourceType.FOLDER) {
                                append(" ${link.bundleChildren.size}件")
                            } else if (link.sourceType == LinkSourceType.APP_APK && link.isMergedSingleApk) {
                                append(" (統合済 .apk 全${link.apkParts.size}個)")
                            } else if (link.sourceType == LinkSourceType.APP_APK && link.isSplitApk) {
                                append(" (.apks 全${link.apkParts.size}個)")
                            } else if (link.sourceType == LinkSourceType.APP_APK && link.is32BitOnly) {
                                append(" (32bit)")
                            }
                            append(" · ")
                            append(MediaStoreHelper.formatBytes(link.sizeBytes))
                            append(" · ${link.downloadCount}回DL · $expiryLabel")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainer
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = pageUrl,
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onCopyUrl, modifier = Modifier.testTag("copy_link_button")) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "URLをコピー", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onShareUrl, modifier = Modifier.testTag("share_link_button")) {
                        Icon(Icons.Rounded.Share, contentDescription = "他アプリでURL共有", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onSendUrlToP2p) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "P2P共有へ送る",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(onClick = onOpenInBrowser) {
                        Icon(
                            Icons.Rounded.OpenInBrowser,
                            contentDescription = "ブラウザで開く",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(onClick = onRevoke, modifier = Modifier.testTag("revoke_link_button")) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = "リンクを停止",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
