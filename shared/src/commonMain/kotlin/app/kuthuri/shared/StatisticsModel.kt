package app.kuthuri.shared

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.kuthuri.domain.BackupStatus
import app.kuthuri.domain.BackupStore
import app.kuthuri.domain.StatisticsStore
import app.kuthuri.domain.StorageStatistics
import app.kuthuri.domain.Usage
import app.kuthuri.transfers.StorageCoordinator
import app.kuthuri.transfers.account
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import okio.FileSystem
import okio.Path

/** What the app keeps on this device besides its index. */
data class LocalUsage(val previews: Usage, val downloads: Usage, val waiting: Usage)

data class StatisticsView(val storage: StorageStatistics, val local: LocalUsage, val backups: List<BackupStatus>)

/** [files] is where the app keeps its own files. */
class StatisticsModel(
    coordinator: StorageCoordinator,
    statistics: StatisticsStore,
    backups: BackupStore,
    private val fileSystem: FileSystem,
    private val files: Path,
) : ViewModel() {
    /** Counted once each time the screen is opened. */
    val view: StateFlow<StatisticsView?> = flow {
        val account = coordinator.status.map { it.account }.filterNotNull().first()
        val schedules = backups.observeStatus(account.id).first().filterNot { it.profile.isImport }
        emit(StatisticsView(statistics.load(account.id), localUsage(), schedules))
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    private fun localUsage(): LocalUsage {
        fun usage(vararg names: String): Usage {
            val sizes = names.map { files / it }.filter(fileSystem::exists)
                .flatMap { fileSystem.listRecursively(it) }
                .mapNotNull { path -> fileSystem.metadataOrNull(path)?.takeIf { it.isRegularFile }?.size }
            return Usage(sizes.size, sizes.sum())
        }
        return LocalUsage(usage("previews", "vault-previews"), usage("restored"), usage("staging"))
    }
}
