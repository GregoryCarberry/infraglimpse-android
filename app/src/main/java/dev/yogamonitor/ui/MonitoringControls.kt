package dev.yogamonitor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.yogamonitor.R
import dev.yogamonitor.metrics.HistoryRange

internal val HistoryRange.compactLabel: String
    get() = when (this) {
        HistoryRange.FIFTEEN_MINUTES -> "15m"
        HistoryRange.ONE_HOUR -> "1h"
        HistoryRange.SIX_HOURS -> "6h"
        HistoryRange.ONE_DAY -> "24h"
    }

internal val HistoryRange.fullDurationLabel: String
    get() = when (this) {
        HistoryRange.FIFTEEN_MINUTES -> "15 minutes"
        HistoryRange.ONE_HOUR, HistoryRange.SIX_HOURS, HistoryRange.ONE_DAY -> label
    }

@Composable
internal fun MonitoringControls(
    selected: HistoryRange,
    onRangeSelected: (HistoryRange) -> Unit,
    onRefresh: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HistoryRange.entries.forEach { range ->
                FilterChip(
                    selected = selected == range,
                    onClick = { onRangeSelected(range) },
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = range.fullDurationLabel },
                    label = { Text(range.compactLabel, Modifier.clearAndSetSemantics {}) },
                )
            }
        }
        MonitoringRefreshButton(onRefresh)
    }
}

@Composable
internal fun MonitoringRefreshButton(onRefresh: () -> Unit) {
    IconButton(onClick = onRefresh, modifier = Modifier.size(48.dp)) {
        Icon(
            painter = painterResource(R.drawable.ic_refresh),
            contentDescription = stringResource(R.string.refresh_monitoring_data),
            modifier = Modifier.size(24.dp),
        )
    }
}
