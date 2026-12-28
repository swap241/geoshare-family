package io.github.vitalyostanin.geoshare.map

import android.text.format.DateFormat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.vitalyostanin.geoshare.R
import io.github.vitalyostanin.geoshare.collection.ActivityCategory
import io.github.vitalyostanin.geoshare.collection.ActivityLogEntry
import io.github.vitalyostanin.geoshare.collection.describeActivityEntry
import io.github.vitalyostanin.geoshare.collection.filterActivityEntries
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Transparent chronological family Activity Log (`limit(100)`, `createdAt desc`).
 * One-shot fetch on open and pull-to-refresh keeps Spark reads bounded.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityLogScreen(
    profiles: Map<String, MemberProfile>,
    ownMemberId: String,
    loadEntries: suspend () -> Result<List<ActivityLogEntry>>,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<ActivityLogEntry>>(emptyList()) }
    var selectedCategory by remember { mutableStateOf(ActivityCategory.ALL) }
    var refreshing by remember { mutableStateOf(false) }
    var loadedOnce by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val ownName = stringResource(R.string.map_member_you)

    suspend fun refresh() {
        refreshing = true
        failed = false
        val result = loadEntries()
        result.onSuccess { entries = it }.onFailure { failed = true }
        loadedOnce = true
        refreshing = false
    }

    LaunchedEffect(Unit) { refresh() }

    val filtered = remember(entries, selectedCategory) {
        filterActivityEntries(entries, selectedCategory)
    }

    Surface(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
            ActivityLogHeader(
                refreshing = refreshing,
                onRefresh = { scope.launch { refresh() } },
                onClose = onClose,
            )
            HorizontalDivider()
            CategoryChips(
                selected = selectedCategory,
                onSelect = { selectedCategory = it },
            )
            HorizontalDivider()

            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { scope.launch { refresh() } },
                modifier = Modifier.fillMaxSize(),
            ) {
                ActivityLogContent(
                    entries = filtered,
                    profiles = profiles,
                    ownMemberId = ownMemberId,
                    ownName = ownName,
                    loadedOnce = loadedOnce,
                    failed = failed,
                )
            }
        }
    }
}

@Composable
private fun ActivityLogHeader(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.activity_log_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
        TextButton(enabled = !refreshing, onClick = onRefresh) {
            Text(text = stringResource(R.string.activity_log_refresh))
        }
        TextButton(onClick = onClose) {
            Text(text = stringResource(R.string.settings_close))
        }
    }
}

@Composable
private fun CategoryChips(
    selected: ActivityCategory,
    onSelect: (ActivityCategory) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ActivityCategory.entries.forEach { category ->
            FilterChip(
                selected = selected == category,
                onClick = { onSelect(category) },
                label = { Text(text = stringResource(categoryLabelRes(category))) },
            )
        }
    }
}

@Composable
private fun ActivityLogContent(
    entries: List<ActivityLogEntry>,
    profiles: Map<String, MemberProfile>,
    ownMemberId: String,
    ownName: String,
    loadedOnce: Boolean,
    failed: Boolean,
) {
    if (failed && entries.isEmpty()) {
        Text(
            text = stringResource(R.string.activity_log_load_failed),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(16.dp),
        )

        return
    }

    if (loadedOnce && entries.isEmpty()) {
        Text(
            text = stringResource(R.string.activity_log_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )

        return
    }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        items(entries, key = { it.id }) { entry ->
            ActivityLogRow(
                entry = entry,
                profiles = profiles,
                ownMemberId = ownMemberId,
                ownName = ownName,
            )
            HorizontalDivider()
        }
    }
}

@Composable
private fun ActivityLogRow(
    entry: ActivityLogEntry,
    profiles: Map<String, MemberProfile>,
    ownMemberId: String,
    ownName: String,
) {
    val context = LocalContext.current
    val actorName = memberName(
        profile = profiles[entry.actorUid],
        memberId = entry.actorUid,
        own = entry.actorUid == ownMemberId,
        ownName = ownName,
        unnamed = unnamedMember(entry.actorUid),
    )
    val targetName = entry.targetUid?.let { targetUid ->
        memberName(
            profile = profiles[targetUid],
            memberId = targetUid,
            own = targetUid == ownMemberId,
            ownName = ownName,
            unnamed = unnamedMember(targetUid),
        )
    }
    val headline = describeActivityEntry(entry, actorName, targetName)
    val timestamp = formatActivityTime(context, entry.createdAtMs)

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(text = headline, style = MaterialTheme.typography.bodyMedium)
        Text(
            text = timestamp,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun categoryLabelRes(category: ActivityCategory): Int = when (category) {
    ActivityCategory.ALL -> R.string.activity_filter_all
    ActivityCategory.PRIVACY -> R.string.activity_filter_privacy
    ActivityCategory.ZONES -> R.string.activity_filter_zones
    ActivityCategory.SAFETY -> R.string.activity_filter_safety
    ActivityCategory.BATTERY -> R.string.activity_filter_battery
}

private fun formatActivityTime(context: android.content.Context, epochMs: Long): String {
    val pattern = if (DateFormat.is24HourFormat(context)) "MMM d, HH:mm" else "MMM d, h:mm a"
    val locales = context.resources.configuration.locales
    val locale = if (locales.isEmpty) Locale.getDefault() else locales[0]

    return Instant.ofEpochMilli(epochMs)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern(pattern, locale))
}
