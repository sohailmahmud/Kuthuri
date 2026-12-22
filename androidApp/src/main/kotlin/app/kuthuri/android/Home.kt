package app.kuthuri.android

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.Account
import app.kuthuri.domain.AuthException
import app.kuthuri.domain.AuthGateway
import app.kuthuri.domain.FileIndex
import app.kuthuri.domain.JobId
import app.kuthuri.domain.StoredFile
import app.kuthuri.domain.TransferDirection
import app.kuthuri.domain.TransferJob
import app.kuthuri.domain.TransferOutcome
import app.kuthuri.domain.TransferState
import app.kuthuri.domain.TransferStore
import app.kuthuri.storage.StorageException
import app.kuthuri.transfers.IndexRecovery
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.StorageStatus
import app.kuthuri.transfers.TransferEngine
import app.kuthuri.transfers.UploadSource
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.source
import org.koin.androidx.compose.koinViewModel

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(
    private val app: Application,
    private val auth: AuthGateway,
    private val coordinator: StorageCoordinator,
    private val index: FileIndex,
    private val transfers: TransferStore,
    private val engine: TransferEngine,
    private val recovery: IndexRecovery,
) : ViewModel() {
    private val account: Account? get() = (coordinator.status.value as? StorageStatus.Ready)?.account
    private val messageQueue = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageQueue.receiveAsFlow()

    val files: StateFlow<List<StoredFile>?> = forAccount { index.observeFiles(it.id) }
    val jobs: StateFlow<List<TransferJob>?> = forAccount { transfers.observeJobs(it.id) }

    private fun <T> forAccount(source: (Account) -> Flow<T>): StateFlow<T?> =
        coordinator.status
            .flatMapLatest { if (it is StorageStatus.Ready) source(it.account) else emptyFlow() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun add(uris: List<Uri>) {
        val account = account ?: return
        viewModelScope.launch {
            for (uri in uris) {
                val source = describe(uri)
                try {
                    engine.enqueueUpload(account.id, source)
                    TransferWorker.enqueue(app)
                } catch (e: StorageException) {
                    messageQueue.send(app.getString(R.string.add_failed, source.name, e.message))
                } catch (_: IOException) {
                    reportUnreadable(source.name)
                } catch (_: SecurityException) {
                    reportUnreadable(source.name)
                }
            }
        }
    }

    private suspend fun reportUnreadable(name: String) =
        messageQueue.send(app.getString(R.string.add_failed, name, app.getString(R.string.unreadable_file)))

    private suspend fun describe(uri: Uri): UploadSource = withContext(Dispatchers.IO) {
        var name: String? = null
        var modified: Long? = null
        // No projection: providers may reject columns they do not know.
        app.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = cursor.getString(it) }
                cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    .takeIf { it >= 0 && !cursor.isNull(it) }?.let { modified = cursor.getLong(it) }
            }
        }
        UploadSource(
            name = name ?: uri.lastPathSegment ?: "file",
            mimeType = app.contentResolver.getType(uri) ?: "application/octet-stream",
            modifiedAt = modified?.takeIf { it > 0 }?.let(Instant::fromEpochMilliseconds),
            open = { app.contentResolver.openInputStream(uri)?.source() ?: throw FileNotFoundException() },
        )
    }

    fun restore(file: StoredFile) = act {
        engine.enqueueRestore(it.id, file.version.id)
        TransferWorker.enqueue(app)
    }

    fun retry(id: JobId) = act {
        engine.retry(id)
        TransferWorker.enqueue(app)
    }

    fun cancel(id: JobId) = act { engine.cancel(id) }

    fun clearFinished() = act { account ->
        jobs.value.orEmpty()
            .filter { it.state == TransferState.COMPLETED || it.state == TransferState.CANCELLED }
            .forEach { engine.discardRestored(it) }
        transfers.clearFinished(account.id)
    }

    fun checkStorage() = act {
        val report = recovery.run(it)
        messageQueue.send(app.getString(R.string.check_result, report.entries, report.newlyMissing))
    }

    fun signOut() {
        viewModelScope.launch {
            try {
                auth.signOut()
            } catch (e: AuthException) {
                messageQueue.send(e.message.orEmpty())
            }
        }
    }

    fun export(id: JobId, target: Uri) = act {
        val job = transfers.find(id) ?: return@act
        val saved = withContext(Dispatchers.IO) {
            try {
                // "wt" truncates, in case an existing longer file was chosen.
                app.contentResolver.openOutputStream(target, "wt")?.use { out ->
                    File(job.localPath).inputStream().use { it.copyTo(out) }
                } != null
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
        messageQueue.send(app.getString(if (saved) R.string.saved else R.string.save_failed))
    }

    private fun act(block: suspend (Account) -> Unit) {
        val account = account ?: return
        viewModelScope.launch {
            try {
                block(account)
            } catch (e: StorageException) {
                messageQueue.send(e.message.orEmpty())
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(viewModel: HomeViewModel = koinViewModel()) {
    val files by viewModel.files.collectAsStateWithLifecycle()
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { viewModel.add(it) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        val id = exporting
        exporting = null
        if (it != null && id != null) viewModel.export(JobId(id), it)
    }

    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text(stringResource(R.string.sign_out_question)) },
            text = { Text(stringResource(R.string.sign_out_explanation)) },
            confirmButton = {
                TextButton({
                    confirmSignOut = false
                    viewModel.signOut()
                }) { Text(stringResource(R.string.sign_out)) }
            },
            dismissButton = {
                TextButton({ confirmSignOut = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    TextButton(viewModel::checkStorage) { Text(stringResource(R.string.check_storage)) }
                    TextButton({ confirmSignOut = true }) { Text(stringResource(R.string.sign_out)) }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton({ pick.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.add_files)) }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            val transfers = jobs.orEmpty()
            if (transfers.isNotEmpty()) {
                item("transfers") {
                    SectionHeader(stringResource(R.string.transfers)) {
                        TextButton(viewModel::clearFinished) { Text(stringResource(R.string.clear_finished)) }
                    }
                }
                items(transfers, key = { it.id.value }) { job ->
                    JobRow(
                        job,
                        onCancel = { viewModel.cancel(job.id) },
                        onRetry = { viewModel.retry(job.id) },
                        onSave = {
                            exporting = job.id.value
                            save.launch(job.version.name)
                        },
                    )
                }
                item("divider") { HorizontalDivider() }
            }
            item("files") { SectionHeader(stringResource(R.string.files)) }
            if (files?.isEmpty() == true) {
                item("empty") { Text(stringResource(R.string.empty), Modifier.padding(16.dp)) }
            }
            items(files.orEmpty(), key = { it.version.fileId.value }) { file ->
                FileRow(file) { viewModel.restore(file) }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, action: @Composable () -> Unit = {}) {
    ListItem(trailingContent = action) { Text(title, style = MaterialTheme.typography.titleMedium) }
}

@Composable
private fun FileRow(file: StoredFile, onRestore: () -> Unit) {
    ListItem(
        supportingContent = {
            if (file.isAvailable) {
                Text(formatSize(file.version.sizeBytes))
            } else {
                Text(stringResource(R.string.unavailable), color = MaterialTheme.colorScheme.error)
            }
        },
        trailingContent = {
            if (file.isAvailable) TextButton(onRestore) { Text(stringResource(R.string.restore)) }
        },
    ) {
        Text(file.version.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
    }
}

@Composable
private fun JobRow(job: TransferJob, onCancel: () -> Unit, onRetry: () -> Unit, onSave: () -> Unit) {
    ListItem(
        supportingContent = {
            val color = if (job.state == TransferState.FAILED) MaterialTheme.colorScheme.error else null
            Text(describe(job), color = color ?: MaterialTheme.colorScheme.onSurfaceVariant)
        },
        trailingContent = {
            when (job.state) {
                TransferState.QUEUED, TransferState.RUNNING ->
                    TextButton(onCancel) { Text(stringResource(R.string.cancel)) }
                TransferState.FAILED -> TextButton(onRetry) { Text(stringResource(R.string.retry)) }
                TransferState.COMPLETED -> if (job.direction == TransferDirection.RESTORE) {
                    TextButton(onSave) { Text(stringResource(R.string.save_as)) }
                }
                TransferState.CANCELLED -> Unit
            }
        },
    ) {
        Text(job.version.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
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

@Composable
private fun formatSize(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)
