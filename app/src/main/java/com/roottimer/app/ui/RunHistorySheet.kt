package com.roottimer.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roottimer.app.R
import com.roottimer.app.RunRecord
import com.roottimer.app.RunStatus
import com.roottimer.app.RunTrigger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RunHistorySheet(
    records: List<RunRecord>,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Surface1,
        contentColor = TextPrimary,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.85f)
                .padding(horizontal = 16.dp)
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.history_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (records.isNotEmpty()) {
                    TextButton(onClick = onClear) {
                        Text(
                            stringResource(R.string.history_clear),
                            color = Danger,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            if (records.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.history_empty),
                        color = TextSecondary,
                        fontSize = 13.sp,
                    )
                }
            } else {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    items(records, key = { it.id }) { record ->
                        RunHistoryCard(record)
                    }
                }
            }
        }
    }
}

@Composable
private fun RunHistoryCard(record: RunRecord) {
    var expanded by remember(record.id) { mutableStateOf(false) }
    val statusColor = when (record.status) {
        RunStatus.SUCCESS -> Accent
        RunStatus.UNVERIFIED, RunStatus.RUNNING -> Warn
        RunStatus.FAILED, RunStatus.INTERRUPTED -> Danger
    }
    val timeFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    Card(
        colors = CardDefaults.cardColors(containerColor = Surface2),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val triggerText = stringResource(
                        if (record.trigger == RunTrigger.AUTO)
                            R.string.history_trigger_auto
                        else R.string.history_trigger_manual
                    )
                    Surface(
                        color = if (record.trigger == RunTrigger.AUTO)
                            Color(0xFF123527) else Color(0xFF232A34),
                        shape = RoundedCornerShape(50),
                    ) {
                        Text(
                            triggerText,
                            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            fontSize = 11.sp,
                            color = if (record.trigger == RunTrigger.AUTO) Accent else TextSecondary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(statusRes(record.status)),
                        color = statusColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        timeFormat.format(Date(record.startedAt)),
                        color = TextSecondary,
                        fontSize = 11.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(
                            R.string.history_exit_fmt,
                            record.exitCode?.toString() ?: "—",
                        ),
                        color = TextSecondary,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(
                        stringResource(
                            if (record.safeMode) R.string.history_safe_on
                            else R.string.history_safe_off
                        ),
                        color = if (record.safeMode) Warn else TextSecondary,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (expanded) stringResource(R.string.history_hide_logs)
                        else stringResource(R.string.history_logs_fmt, record.logs.size),
                        color = Accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                Spacer(Modifier.height(4.dp))
                val rootedAt = record.rootedAt
                    ?: record.finishedAt?.takeIf { record.ksuLoaded }
                Text(
                    stringResource(
                        R.string.history_root_time_fmt,
                        rootedAt?.let { formatDuration(it - record.startedAt) } ?: "—",
                    ),
                    color = if (rootedAt != null) Accent else TextSecondary,
                    fontSize = 12.sp,
                )
            }
            if (expanded) {
                Spacer(Modifier.height(10.dp))
                if (record.logs.isEmpty()) {
                    Text(
                        stringResource(R.string.history_no_logs),
                        color = TextSecondary,
                        fontSize = 11.sp,
                    )
                } else {
                    Surface(
                        color = Term,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                    ) {
                        Column(
                            Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp)
                        ) {
                            record.logs.forEach { line ->
                                val color = when {
                                    line.contains("ROOT OK") || line.contains("KSU_LOADED") ||
                                        line.contains("성공") || line.contains("verified") -> Accent
                                    line.contains("실패") || line.contains("error") ||
                                        line.contains("[-]") -> Danger
                                    line.contains("[!]") || line.contains("warn") -> Warn
                                    else -> Color(0xFFB7C2CE)
                                }
                                Text(
                                    line,
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = color,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return if (minutes > 0) "${minutes}m ${seconds}s" else "${seconds}s"
}

private fun statusRes(status: RunStatus): Int = when (status) {
    RunStatus.RUNNING -> R.string.history_status_running
    RunStatus.SUCCESS -> R.string.history_status_success
    RunStatus.UNVERIFIED -> R.string.history_status_unverified
    RunStatus.FAILED -> R.string.history_status_failed
    RunStatus.INTERRUPTED -> R.string.history_status_interrupted
}
