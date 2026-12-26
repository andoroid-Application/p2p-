package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.p2p.LogCategory
import com.example.p2p.ProtocolLogEntry
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SignalTealBright
import com.example.ui.theme.RelayAmberBright
import com.example.ui.theme.TerminalBgDark
import com.example.ui.theme.TerminalInkLight
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ProtocolLogScreen(
    logs: List<ProtocolLogEntry>,
    selectedFilter: LogCategory?,
    onSelectFilter: (LogCategory?) -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val filteredLogs = remember(logs, selectedFilter) {
        if (selectedFilter == null) logs else logs.filter { it.category == selectedFilter }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Filter chips + clear
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = selectedFilter == null,
                    onClick = { onSelectFilter(null) },
                    label = { Text("すべて") }
                )
                LogCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = selectedFilter == cat,
                        onClick = { onSelectFilter(cat) },
                        label = { Text(cat.labelJa) }
                    )
                }
            }
            TextButton(
                onClick = onClearLogs,
                modifier = Modifier.testTag("clear_logs_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(2.dp))
                Text("消去")
            }
        }

        // Terminal-style log viewport
        Surface(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            shape = RoundedCornerShape(20.dp),
            color = TerminalBgDark,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        ) {
            if (filteredLogs.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "プロトコルログはありません",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.titleSmall,
                        color = TerminalInkLight.copy(alpha = 0.7f)
                    )
                    Text(
                        text = "PING / SEND / LIST / FETCH がここにリアルタイム表示されます",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = TerminalInkLight.copy(alpha = 0.45f),
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredLogs, key = { it.id }) { log ->
                        LogRow(entry = log)
                    }
                }
            }
        }
    }
}

@Composable
private fun LogRow(entry: ProtocolLogEntry) {
    val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(entry.timestampMs))
    val tagColor: Color = when (entry.category) {
        LogCategory.NET -> SignalTealBright
        LogCategory.STORAGE -> Color(0xFF7DD3FC)
        LogCategory.SERVICE -> RelayAmberBright
        LogCategory.ERROR -> Color(0xFFFCA5A5)
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = time,
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = TerminalInkLight.copy(alpha = 0.5f)
            )
            Text(
                text = "[${entry.category.labelJa}]",
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = tagColor
            )
            Text(
                text = entry.direction.symbol,
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = tagColor
            )
        }
        Text(
            text = entry.message,
            fontFamily = MonoFontFamily,
            style = MaterialTheme.typography.bodySmall,
            color = if (entry.category == LogCategory.ERROR) Color(0xFFFECACA) else TerminalInkLight
        )
    }
}
