package app.kuthuri.android

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.JobId
import app.kuthuri.domain.TransferDirection
import app.kuthuri.domain.TransferJob
import app.kuthuri.domain.TransferOutcome
import app.kuthuri.domain.TransferState
import app.kuthuri.shared.Notice

@Composable
fun TransferList(viewModel: ExplorerViewModel) {
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        val id = exporting
        exporting = null
        if (it != null && id != null) viewModel.export(JobId(id), it)
    }
    val open = { job: TransferJob ->
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(viewModel.shareableUri(job), job.version.mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            viewModel.report(Notice.NO_APP)
        }
    }
    val current = jobs ?: return
    if (current.isEmpty()) return EmptyMessage(R.string.empty_transfers)
    LazyColumn {
        items(current, key = { it.id.value }) { job ->
            // Its details are only readable in the vault.
            val isSealed = job.version.sealed != null
            ListItem(
                supportingContent = {
                    val failed = job.state == TransferState.FAILED
                    val colors = MaterialTheme.colorScheme
                    Text(describe(job), color = if (failed) colors.error else colors.onSurfaceVariant)
                },
                trailingContent = {
                    when (job.state) {
                        TransferState.QUEUED, TransferState.RUNNING ->
                            TextButton({ viewModel.cancel(job.id) }) { Text(stringResource(R.string.cancel)) }
                        TransferState.FAILED ->
                            TextButton({ viewModel.retry(job.id) }) { Text(stringResource(R.string.retry)) }
                        TransferState.COMPLETED -> if (job.direction == TransferDirection.RESTORE && !isSealed) {
                            Row {
                                TextButton({ open(job) }) { Text(stringResource(R.string.open)) }
                                TextButton({
                                    exporting = job.id.value
                                    save.launch(job.version.name)
                                }) { Text(stringResource(R.string.save_as)) }
                            }
                        }
                        TransferState.CANCELLED -> Unit
                    }
                },
            ) {
                Text(if (isSealed) stringResource(R.string.vault_file) else job.version.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
        }
    }
}

@Composable
private fun describe(job: TransferJob): String = when (job.state) {
    TransferState.QUEUED -> job.lastError?.let { stringResource(R.string.state_queued_after_error, it) }
        ?: stringResource(R.string.state_queued)
    TransferState.RUNNING -> stringResource(
        if (job.direction == TransferDirection.UPLOAD) R.string.state_uploading else R.string.state_restoring,
        formatSize(job.bytesDone),
        formatSize(job.version.sizeBytes),
    )
    TransferState.FAILED -> stringResource(R.string.state_failed, job.lastError.orEmpty())
    TransferState.CANCELLED -> stringResource(R.string.state_cancelled)
    TransferState.COMPLETED -> stringResource(
        when (job.outcome) {
            TransferOutcome.REFERENCED -> R.string.state_referenced
            TransferOutcome.ALREADY_STORED -> R.string.state_already_stored
            TransferOutcome.RESTORED -> R.string.state_restored
            TransferOutcome.UPLOADED, null -> R.string.state_uploaded
        },
    )
}
