package app.kuthuri.android

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.BackupStatus
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.StatisticsStore
import app.kuthuri.domain.StorageStatistics
import app.kuthuri.domain.TransferDay
import app.kuthuri.domain.Usage
import app.kuthuri.transfers.StorageCoordinator
import java.io.File
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.koin.compose.viewmodel.koinViewModel

/** What the app keeps on this device besides its index. */
data class LocalUsage(val previews: Usage, val downloads: Usage, val waiting: Usage)

data class StatisticsView(val storage: StorageStatistics, val local: LocalUsage, val backups: List<BackupStatus>)

class StatisticsViewModel(
    private val app: Application,
    coordinator: StorageCoordinator,
    statistics: StatisticsStore,
    backups: BackupStore,
) : ViewModel() {
    /** Counted once each time the screen is opened. */
    val view: StateFlow<StatisticsView?> = flow {
        val account = coordinator.status.map { it.account }.filterNotNull().first()
        emit(StatisticsView(statistics.load(account.id), localUsage(), backups.observeStatus(account.id).first().filterNot { it.profile.isImport }))
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    private fun localUsage(): LocalUsage {
        fun usage(vararg names: String): Usage {
            val files = names.flatMap { name ->
                File(app.noBackupFilesDir, name).walk().filter { it.isFile }.map { it.length() }
            }
            return Usage(files.size, files.sum())
        }
        return LocalUsage(usage("previews", "vault-previews"), usage("restored"), usage("staging"))
    }
}

@Composable
fun StatisticsScreen(onClose: () -> Unit, onCheck: () -> Unit, viewModel: StatisticsViewModel = koinViewModel()) =
    Page(stringResource(R.string.storage), onClose) {
        val view by viewModel.view.collectAsStateWithLifecycle()
        val (storage, local, backups) = view ?: return@Page

        Section(R.string.library_size, R.string.library_size_explanation) {
            Line(stringResource(R.string.total), storage.byCategory.values.sum())
            for ((category, label) in CATEGORIES) storage.byCategory[category]?.let { Line(stringResource(label), it) }
            Line(stringResource(R.string.vault), storage.vault)
            Line(stringResource(R.string.trash), storage.trash)
            Line(stringResource(R.string.earlier_versions), storage.oldVersions)
        }
        Section(R.string.remote_size, R.string.remote_size_explanation) {
            Line(stringResource(R.string.estimate), storage.remote)
            Line(stringResource(R.string.saved_by_sharing), storage.duplicates)
            TextButton(onCheck) { Text(stringResource(R.string.check_storage)) }
        }
        Section(R.string.local_size, R.string.local_size_explanation) {
            Line(stringResource(R.string.previews), local.previews)
            Line(stringResource(R.string.downloaded), local.downloads)
            Line(stringResource(R.string.waiting_to_send), local.waiting)
        }
        Section(R.string.transfer_history, R.string.transfer_history_explanation) {
            Transfers(R.string.last_30_days, storage.days.filter { it.day > Clock.System.now() - 30.days })
            Transfers(R.string.last_year, storage.days.filter { it.day > Clock.System.now() - 365.days })
        }
        if (backups.isNotEmpty()) {
            Section(R.string.backup, null) {
                for (backup in backups) {
                    val run = backup.lastRun
                    Amount(
                        backup.profile.name,
                        listOfNotNull(
                            pluralStringResource(R.plurals.backed_up, backup.stored, backup.stored),
                            run?.let { stringResource(R.string.backup_last, relative(it.finishedAt ?: it.startedAt)) },
                        ).joinToString("\n"),
                    )
                }
            }
        }
    }

private fun Collection<Usage>.sum() = Usage(sumOf { it.count }, sumOf { it.bytes })

@Composable
private fun Section(title: Int, explanation: Int?, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        explanation?.let {
            Text(
                stringResource(it), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        content()
    }
}

@Composable
private fun Transfers(title: Int, days: List<TransferDay>) {
    Text(stringResource(title), style = MaterialTheme.typography.labelLarge)
    Line(stringResource(R.string.uploaded), days.map { it.uploaded }.sum())
    Line(stringResource(R.string.downloaded), days.map { it.downloaded }.sum())
}

@Composable
private fun Line(label: String, usage: Usage) = Amount(
    label, pluralStringResource(R.plurals.files_and_size, usage.count, usage.count, formatSize(usage.bytes)),
)

@Composable
private fun Amount(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
        Text(label, Modifier.weight(1f))
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
