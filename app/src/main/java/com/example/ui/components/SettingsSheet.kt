package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.p2p.P2pConfig
import com.example.p2p.P2pProtocol

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    currentConfig: P2pConfig,
    onDismiss: () -> Unit,
    onSave: (
        displayName: String,
        hostAddress: String,
        portText: String,
        allowLanBind: Boolean,
        autoSaveText: Boolean,
        shouldReconnect: Boolean
    ) -> Unit,
    onClearHistory: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var displayName by remember(currentConfig) { mutableStateOf(currentConfig.displayName) }
    var hostAddress by remember(currentConfig) { mutableStateOf(currentConfig.hostAddress) }
    var portText by remember(currentConfig) { mutableStateOf(currentConfig.port.toString()) }
    var allowLanBind by remember(currentConfig) { mutableStateOf(currentConfig.allowLanBind) }
    var autoSaveText by remember(currentConfig) { mutableStateOf(currentConfig.autoSaveTextToDownloads) }

    val connectionChanged = hostAddress.trim() != currentConfig.hostAddress ||
        portText.trim() != currentConfig.port.toString() ||
        allowLanBind != currentConfig.allowLanBind

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "接続・共有設定",
                    style = MaterialTheme.typography.headlineSmall
                )
                TextButton(
                    onClick = {
                        hostAddress = P2pProtocol.DEFAULT_HOST
                        portText = P2pProtocol.DEFAULT_PORT.toString()
                        allowLanBind = false
                    },
                    modifier = Modifier.testTag("reset_endpoint_button")
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("標準に戻す")
                }
            }

            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it },
                label = { Text("あなたの表示名") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_display_name_input"),
                shape = RoundedCornerShape(14.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = hostAddress,
                    onValueChange = { hostAddress = it },
                    label = { Text("接続先ホスト") },
                    supportingText = { Text("標準: 127.0.0.1") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1.7f)
                        .testTag("settings_host_input"),
                    shape = RoundedCornerShape(14.dp)
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { if (it.length <= 5 && it.all(Char::isDigit)) portText = it },
                    label = { Text("ポート") },
                    supportingText = { Text("標準: 8765") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_port_input"),
                    shape = RoundedCornerShape(14.dp)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "LANからの接続を許可",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "OFF時は127.0.0.1のみ待受。ONにすると0.0.0.0で別端末からも接続可能",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = allowLanBind,
                    onCheckedChange = { allowLanBind = it },
                    modifier = Modifier.testTag("settings_lan_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "受信テキストも自動保存",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "ファイルは常にDownloadsへ保存。ONでテキストも.txtとして自動保存",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = autoSaveText,
                    onCheckedChange = { autoSaveText = it },
                    modifier = Modifier.testTag("settings_autosave_text_switch")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onClearHistory,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_clear_history_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("履歴を消去")
                }
                Button(
                    onClick = {
                        onSave(
                            displayName,
                            hostAddress,
                            portText,
                            allowLanBind,
                            autoSaveText,
                            connectionChanged
                        )
                    },
                    modifier = Modifier
                        .weight(1.2f)
                        .testTag("settings_save_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(if (connectionChanged) "保存して再接続" else "保存")
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
