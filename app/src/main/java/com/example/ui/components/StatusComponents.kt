package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.p2p.P2pServiceState
import com.example.p2p.PeerInfo
import com.example.p2p.PeerRole
import com.example.p2p.TargetScope
import com.example.ui.theme.MonoFontFamily

@Composable
fun RoleBadgePill(
    role: PeerRole,
    isRunning: Boolean,
    modifier: Modifier = Modifier
) {
    val bgColor: Color
    val fgColor: Color
    when {
        !isRunning -> {
            bgColor = MaterialTheme.colorScheme.surfaceContainerHigh
            fgColor = MaterialTheme.colorScheme.onSurfaceVariant
        }
        role == PeerRole.HOST -> {
            bgColor = MaterialTheme.colorScheme.primaryContainer
            fgColor = MaterialTheme.colorScheme.onPrimaryContainer
        }
        role == PeerRole.GUEST -> {
            bgColor = MaterialTheme.colorScheme.secondaryContainer
            fgColor = MaterialTheme.colorScheme.onSecondaryContainer
        }
        else -> {
            bgColor = MaterialTheme.colorScheme.tertiaryContainer
            fgColor = MaterialTheme.colorScheme.onTertiaryContainer
        }
    }

    val dotColor = when {
        !isRunning -> MaterialTheme.colorScheme.outline
        role == PeerRole.HOST -> MaterialTheme.colorScheme.primary
        role == PeerRole.GUEST -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.tertiary
    }

    val pulse = rememberInfiniteTransition(label = "role_pulse")
    val dotAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot_alpha"
    )

    Surface(
        color = bgColor,
        shape = CircleShape,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .alpha(if (isRunning) dotAlpha else 1f)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = if (!isRunning) "停止中" else role.labelJa,
                style = MaterialTheme.typography.titleSmall,
                color = fgColor,
                maxLines = 1
            )
            if (isRunning && role != PeerRole.UNKNOWN) {
                Text(
                    text = role.wireName,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = MonoFontFamily,
                    color = fgColor.copy(alpha = 0.78f),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
fun CountdownPollRing(
    secondsRemaining: Int,
    totalSeconds: Int = 5,
    isRunning: Boolean,
    isCheckingNow: Boolean,
    color: Color,
    trackColor: Color,
    size: Dp = 36.dp
) {
    val fractionTarget = if (!isRunning) 0f
    else (secondsRemaining.toFloat() / totalSeconds.toFloat()).coerceIn(0f, 1f)

    val animatedFraction by animateFloatAsState(
        targetValue = fractionTarget,
        animationSpec = tween(durationMillis = 220, easing = LinearEasing),
        label = "poll_ring"
    )

    Box(
        modifier = Modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val strokeWidth = 3.5.dp.toPx()
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
            drawArc(
                color = if (isCheckingNow) color else color.copy(alpha = 0.9f),
                startAngle = -90f,
                sweepAngle = animatedFraction * 360f,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }
        Text(
            text = if (!isRunning) "–" else "${secondsRemaining}s",
            fontFamily = MonoFontFamily,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (isRunning) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun ConnectionStatusBanner(
    state: P2pServiceState,
    onCheckNow: () -> Unit,
    onRoleBadgeClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = when {
        !state.isRunning -> MaterialTheme.colorScheme.outline
        state.role == PeerRole.HOST -> MaterialTheme.colorScheme.primary
        state.role == PeerRole.GUEST -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.tertiary
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 1.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onRoleBadgeClick)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RoleBadgePill(role = state.role, isRunning = state.isRunning)
                    Text(
                        text = state.config.displayName,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${state.config.hostAddress}:${state.config.port}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    state.lastPingLatencyMs?.let { ms ->
                        Text(
                            text = "· ${ms}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = accent,
                            maxLines = 1
                        )
                    }
                    if (state.queueSnapshot.isNotEmpty()) {
                        Text(
                            text = "· ホスト待機${state.queueSnapshot.size}件",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            maxLines = 1
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CountdownPollRing(
                    secondsRemaining = state.secondsUntilNextPoll,
                    totalSeconds = 5,
                    isRunning = state.isRunning,
                    isCheckingNow = state.isCheckingNow,
                    color = accent,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
                FilledTonalButton(
                    onClick = onCheckNow,
                    enabled = state.isRunning,
                    modifier = Modifier.testTag("check_now_button"),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 12.dp,
                        vertical = 0.dp
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "今すぐ確認",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun TargetSelectorBar(
    selectedTarget: String,
    myClientId: String,
    peers: List<PeerInfo>,
    onSelectTarget: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val otherPeers = peers.filter { it.clientId != myClientId }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "宛先",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 2.dp)
        )
        TargetScope.entries.forEach { scope ->
            val selected = selectedTarget == scope.wireName
            FilterChip(
                selected = selected,
                onClick = { onSelectTarget(scope.wireName) },
                modifier = Modifier.testTag("target_chip_${scope.wireName.lowercase()}"),
                label = {
                    Text(
                        text = scope.labelJa,
                        style = MaterialTheme.typography.labelLarge
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = when (scope) {
                            TargetScope.ALL -> Icons.Rounded.AllInclusive
                            TargetScope.HOST -> Icons.Rounded.Hub
                            TargetScope.GUEST -> Icons.Rounded.Smartphone
                        },
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
        otherPeers.forEach { peer ->
            val selected = selectedTarget == peer.clientId
            FilterChip(
                selected = selected,
                onClick = { onSelectTarget(peer.clientId) },
                label = {
                    Text(
                        text = peer.displayName,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            )
        }
    }
}

fun targetRoleLabel(targetRole: String, peers: List<PeerInfo>): String {
    return when (targetRole.uppercase()) {
        TargetScope.ALL.wireName -> "全員"
        TargetScope.HOST.wireName -> "ホスト"
        TargetScope.GUEST.wireName -> "ゲスト"
        else -> peers.firstOrNull { it.clientId.equals(targetRole, ignoreCase = true) }?.displayName ?: targetRole
    }
}
