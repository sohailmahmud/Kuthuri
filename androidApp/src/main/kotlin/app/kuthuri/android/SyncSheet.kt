package app.kuthuri.android

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncSheet(viewModel: ExplorerViewModel, onDone: () -> Unit) {
    val overview by viewModel.overview.collectAsStateWithLifecycle()
    ModalBottomSheet(onDone) {
        val current = overview ?: return@ModalBottomSheet
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.sync), style = MaterialTheme.typography.titleLarge)
            val last = current.lastSyncedAt?.let { relative(it) }
            Text(if (last == null) stringResource(R.string.never_synced) else stringResource(R.string.last_synced, last))
            if (current.pendingChanges > 0) {
                Text(pluralStringResource(R.plurals.pending_changes, current.pendingChanges, current.pendingChanges))
            }
            if (current.conflicts > 0) {
                TextButton({
                    onDone()
                    viewModel.showConflicts()
                }) { Text(pluralStringResource(R.plurals.conflicts, current.conflicts, current.conflicts)) }
            }
            Button(viewModel::syncNow) { Text(stringResource(R.string.sync_now)) }
            Text(stringResource(R.string.devices), style = MaterialTheme.typography.titleMedium)
            for (device in current.devices) {
                Column {
                    Text(device.name)
                    val seen = device.lastSeenAt
                    val detail = when {
                        device.isThisDevice -> stringResource(R.string.this_device)
                        seen != null -> stringResource(R.string.last_change, relative(seen))
                        else -> null
                    }
                    if (detail != null) {
                        Text(
                            detail, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun relative(time: Instant): String =
    DateUtils.getRelativeTimeSpanString(
        time.toEpochMilliseconds(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
    ).toString()
