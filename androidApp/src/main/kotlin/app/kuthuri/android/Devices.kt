package app.kuthuri.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun DevicesPage(onBack: () -> Unit, viewModel: ExplorerViewModel) = Page(stringResource(R.string.devices), onBack) {
    val overview by viewModel.overview.collectAsStateWithLifecycle()
    val current = overview ?: return@Page
    Group(inset = 60) {
        for (device in current.devices) {
            val note = device.lastSeenAt?.let { stringResource(R.string.last_change, relative(it)) }
            Line(device.name, icon = R.drawable.i_phone, note = if (device.isThisDevice) stringResource(R.string.this_device) else note)
        }
    }
    Group(note = stringResource(R.string.devices_note)) {
        Line(
            current.lastSyncedAt?.let { stringResource(R.string.last_synced, relative(it)) } ?: stringResource(R.string.never_synced),
            note = current.pendingChanges.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.pending_changes, it, it) },
        )
        if (current.conflicts > 0) {
            Line(
                pluralStringResource(R.plurals.conflicts, current.conflicts, current.conflicts), opens = true,
                onClick = { viewModel.navigator.show(Place.Fixed.CONFLICTS) },
            )
        }
        ActionLine(stringResource(R.string.sync_now), onClick = viewModel::syncNow)
    }
}
