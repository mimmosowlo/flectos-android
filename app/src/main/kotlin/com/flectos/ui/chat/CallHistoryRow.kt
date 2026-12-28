package com.flectos.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.data.local.entities.CallRecordEntity
import java.text.DateFormat
import java.util.Date

internal fun formatCallHistoryDuration(sec: Long): String {
    val safe = sec.coerceAtLeast(0L)
    val m = safe / 60L
    val s = safe % 60L
    return "%d:%02d".format(m, s)
}

@Composable
internal fun callHistoryLabel(call: CallRecordEntity): String {
    val isVideo = call.media == CallRecordEntity.MEDIA_VIDEO
    val isIn = call.direction == CallRecordEntity.DIR_IN
    val kind = stringResource(if (isVideo) R.string.call_kind_video else R.string.call_kind_call)
    return when (call.outcome) {
        CallRecordEntity.OUTCOME_ANSWERED -> stringResource(
            if (isIn) R.string.call_history_answered_in else R.string.call_history_answered_out,
            kind,
            formatCallHistoryDuration(call.durationSec),
        )
        CallRecordEntity.OUTCOME_MISSED -> stringResource(
            if (isIn) R.string.call_history_missed_in else R.string.call_history_missed_out,
            kind,
        )
        CallRecordEntity.OUTCOME_DECLINED -> stringResource(
            if (isIn) R.string.call_history_declined_in else R.string.call_history_declined_out,
            kind,
        )
        CallRecordEntity.OUTCOME_CANCELLED -> stringResource(R.string.call_history_cancelled, kind)
        else -> stringResource(R.string.call_history_failed, kind)
    }
}

@Composable
internal fun CallHistoryRow(
    call: CallRecordEntity,
    onCallBack: (() -> Unit)? = null,
) {
    val isVideo = call.media == CallRecordEntity.MEDIA_VIDEO
    val isMissedIn = call.direction == CallRecordEntity.DIR_IN && call.outcome == CallRecordEntity.OUTCOME_MISSED
    val label = callHistoryLabel(call)
    val locale = LocalConfiguration.current.locales[0] ?: java.util.Locale.getDefault()
    val timeLabel = DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(Date(call.startedAt * 1000L))
    val containerColor = if (isMissedIn) {
        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)
    }
    val contentColor = if (isMissedIn) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (onCallBack != null) {
            Surface(
                onClick = onCallBack,
                shape = RoundedCornerShape(999.dp),
                color = containerColor,
            ) {
                CallHistoryPillContent(
                    isVideo = isVideo,
                    label = label,
                    relayUsed = call.relayUsed,
                    timeLabel = timeLabel,
                    contentColor = contentColor,
                )
            }
        } else {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = containerColor,
            ) {
                CallHistoryPillContent(
                    isVideo = isVideo,
                    label = label,
                    relayUsed = call.relayUsed,
                    timeLabel = timeLabel,
                    contentColor = contentColor,
                )
            }
        }
    }
}

@Composable
private fun CallHistoryPillContent(
    isVideo: Boolean,
    label: String,
    relayUsed: Boolean,
    timeLabel: String,
    contentColor: androidx.compose.ui.graphics.Color,
) {
    Row(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = if (isVideo) Icons.Default.Videocam else Icons.Default.Call,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
        )
        if (relayUsed) {
            Icon(
                imageVector = Icons.Default.Shield,
                contentDescription = null,
                tint = contentColor.copy(alpha = 0.75f),
                modifier = Modifier.size(13.dp),
            )
        }
        Text(
            text = timeLabel,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor.copy(alpha = 0.7f),
        )
    }
}
