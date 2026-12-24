package app.kuthuri.android

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kuthuri.domain.JobId
import app.kuthuri.domain.TransferDirection
import app.kuthuri.domain.TransferJob
import app.kuthuri.domain.TransferOutcome
import app.kuthuri.domain.TransferState
import app.kuthuri.shared.Notice
import org.koin.compose.viewmodel.koinViewModel

/** What the app is sending and fetching, and what it did. */
@Composable
fun ActivityPage(viewModel: ExplorerViewModel, backups: BackupViewModel = koinViewModel()) {
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val profiles by backups.profiles.collectAsStateWithLifecycle()
    val all = jobs ?: return Page(stringResource(R.string.activity), onBack = null) {}
    val working = profiles.orEmpty().filter { it.activity != null && it.status.profile.isEnabled }
    val now = all.filter { it.state == TransferState.QUEUED || it.state == TransferState.RUNNING }
    val failed = all.filter { it.state == TransferState.FAILED }
    val done = all.filter { it.state == TransferState.COMPLETED || it.state == TransferState.CANCELLED }
    Page(
        stringResource(R.string.activity), onBack = null,
        trailing = { if (done.isNotEmpty()) Pill { PillText(stringResource(R.string.clear), onClick = viewModel::clearFinished) } },
    ) {
        if (working.isNotEmpty()) {
            Group(note = stringResource(R.string.activity_note)) {
                for (view in working) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(view.status.profile.name)
                        Note(view.inWords())
                        view.progress?.let { Bar(it) }
                    }
                }
            }
        }
        if (all.isEmpty() && working.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(top = 120.dp)) { Quiet() }
        }
        for ((title, part) in listOf(R.string.now to now, R.string.failed to failed, R.string.finished to done)) {
            if (part.isNotEmpty()) Group(title = stringResource(title), inset = 74) { for (job in part) Job(job, viewModel) }
        }
    }
}

@Composable
private fun Quiet() = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
    Text(stringResource(R.string.empty_activity), style = MaterialTheme.typography.headlineSmall)
    Note(stringResource(R.string.empty_activity_text))
}

@Composable
private fun Job(job: TransferJob, viewModel: ExplorerViewModel) {
    val context = LocalContext.current
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        val id = exporting
        exporting = null
        if (it != null && id != null) viewModel.export(JobId(id), it)
    }
    val open = {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(viewModel.shareableUri(job), job.version.mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            viewModel.report(Notice.NO_APP)
        }
    }
    // Its details are only readable in the vault.
    val isSealed = job.version.sealed != null
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 9.dp, bottom = 9.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(9.dp))) { if (isSealed) PlaceholderIcon(R.drawable.i_lock) else Preview(job.version, viewModel) }
        Column(Modifier.weight(1f)) {
            Text(if (isSealed) stringResource(R.string.vault_file) else job.version.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Note(describe(job), isProblem = job.state == TransferState.FAILED)
            if (job.state == TransferState.RUNNING && job.version.sizeBytes > 0) Bar(job.bytesDone.toFloat() / job.version.sizeBytes)
        }
        when (job.state) {
            TransferState.QUEUED, TransferState.RUNNING -> PillButton(R.drawable.i_x, R.string.cancel) { viewModel.cancel(job.id) }
            TransferState.FAILED -> Link(stringResource(R.string.retry)) { viewModel.retry(job.id) }
            TransferState.COMPLETED -> if (job.direction == TransferDirection.RESTORE && !isSealed) {
                Link(stringResource(R.string.open), onClick = open)
                PillButton(R.drawable.i_down, R.string.save_as) {
                    exporting = job.id.value
                    save.launch(job.version.name)
                }
            }
            TransferState.CANCELLED -> Unit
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
    TransferState.FAILED -> job.lastError ?: stringResource(R.string.failed)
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
